#include <jni.h>
#include <atomic>
#include <string>
#include <vector>
#include "whisper.h"

static std::atomic<int> progress{0};
static std::atomic<bool> cancelled{false};

static std::vector<float> toVector(JNIEnv *env, jfloatArray arr) {
    jsize n = env->GetArrayLength(arr);
    std::vector<float> v(n);
    env->GetFloatArrayRegion(arr, 0, n, v.data());
    return v;
}

extern "C" JNIEXPORT jlong JNICALL
Java_uz_stenogramma_Whisper_nativeInit(JNIEnv *env, jobject, jstring path) {
    cancelled.store(false);
    progress.store(0);
    const char *p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    cp.flash_attn = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_uz_stenogramma_Whisper_nativeFree(JNIEnv *, jobject, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_uz_stenogramma_Whisper_nativeIsMultilingual(JNIEnv *, jobject, jlong handle) {
    return whisper_is_multilingual(reinterpret_cast<whisper_context *>(handle)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_uz_stenogramma_Whisper_nativeProgress(JNIEnv *, jobject) {
    return progress.load();
}

extern "C" JNIEXPORT void JNICALL
Java_uz_stenogramma_Whisper_nativeCancel(JNIEnv *, jobject) {
    cancelled.store(true);
}

// Сравнивает вероятности русского и узбекского для выбора одного загруженного файла.
extern "C" JNIEXPORT jstring JNICALL
Java_uz_stenogramma_Whisper_nativeDetectRuUz(JNIEnv *env, jobject, jlong handle,
                                           jfloatArray samples, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (!ctx || cancelled.load()) return nullptr;
    auto pcm = toVector(env, samples);
    if (whisper_pcm_to_mel(ctx, pcm.data(), (int) pcm.size(), threads) != 0) return nullptr;
    std::vector<float> probs(whisper_lang_max_id() + 1);
    if (whisper_lang_auto_detect(ctx, 0, threads, probs.data()) < 0 || cancelled.load()) return nullptr;
    const int ru = whisper_lang_id("ru");
    const int uz = whisper_lang_id("uz");
    if (ru < 0 || uz < 0 || ru >= (int) probs.size() || uz >= (int) probs.size()) return nullptr;
    return env->NewStringUTF(probs[ru] >= probs[uz] ? "ru" : "uz");
}

// Возвращает строки "начало\tконец\tязык\tтекст\n" в UTF-8.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_uz_stenogramma_Whisper_nativeTranscribe(JNIEnv *env, jobject, jlong handle,
                                             jfloatArray samples, jstring language, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (!ctx) return nullptr;
    std::vector<float> pcm = toVector(env, samples);
    const char *lang = env->GetStringUTFChars(language, nullptr);
    if (!lang) return nullptr;
    const std::string requested(lang);
    progress.store(0);

    whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.n_threads = threads;
    wp.language = lang;
    wp.detect_language = false;
    const bool uzbek = requested == "uz";
    // NavAI Uzbek weights use un-timestamped short speech chunks.
    wp.no_timestamps = uzbek;
    wp.single_segment = uzbek;
    wp.translate = false;
    wp.no_context = true;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_special = false;
    wp.print_timestamps = false;
    wp.progress_callback = [](whisper_context *, whisper_state *, int p, void *) { progress.store(p); };
    wp.abort_callback = [](void *) -> bool { return cancelled.load(); };

    int rc = whisper_full(ctx, wp, pcm.data(), (int) pcm.size());
    env->ReleaseStringUTFChars(language, lang);
    if (rc != 0 || cancelled.load()) return nullptr;

    const char *detected = whisper_lang_str(whisper_full_lang_id(ctx));
    const std::string result_lang = requested == "auto" && detected ? detected : requested;
    std::string out;
    int n = whisper_full_n_segments(ctx);
    for (int i = 0; i < n; i++) {
        std::string text = whisper_full_get_segment_text(ctx, i);
        for (char &c : text) if (c == '\n' || c == '\t' || c == '\r') c = ' ';
        out += std::to_string(uzbek ? 0LL : (long long) whisper_full_get_segment_t0(ctx, i)) + "\t";
        out += std::to_string(uzbek ? (long long) pcm.size() * 100 / WHISPER_SAMPLE_RATE
                                    : (long long) whisper_full_get_segment_t1(ctx, i)) + "\t";
        out += result_lang + "\t" + text + "\n";
    }
    progress.store(100);
    jbyteArray result = env->NewByteArray((jsize) out.size());
    if (result && !out.empty()) {
        env->SetByteArrayRegion(result, 0, (jsize) out.size(),
                                reinterpret_cast<const jbyte *>(out.data()));
    }
    return result;
}

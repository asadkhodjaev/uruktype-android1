#include <jni.h>
#include <string>
#include <vector>
#include "whisper.h"

static std::vector<float> toVector(JNIEnv *env, jfloatArray arr) {
    jsize n = env->GetArrayLength(arr);
    std::vector<float> v(n);
    env->GetFloatArrayRegion(arr, 0, n, v.data());
    return v;
}

extern "C" JNIEXPORT jlong JNICALL
Java_uz_stenogramma_Whisper_nativeInit(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_uz_stenogramma_Whisper_nativeFree(JNIEnv *, jobject, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

// Выбор между узбекским и русским: сравниваются только эти две вероятности.
extern "C" JNIEXPORT jboolean JNICALL
Java_uz_stenogramma_Whisper_nativeIsRussian(JNIEnv *env, jobject, jlong handle,
                                            jfloatArray samples, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    std::vector<float> pcm = toVector(env, samples);
    if (whisper_pcm_to_mel(ctx, pcm.data(), (int) pcm.size(), threads) != 0) return JNI_FALSE;
    std::vector<float> probs(whisper_lang_max_id() + 1, 0.0f);
    if (whisper_lang_auto_detect(ctx, 0, threads, probs.data()) < 0) return JNI_FALSE;
    return probs[whisper_lang_id("ru")] > probs[whisper_lang_id("uz")] ? JNI_TRUE : JNI_FALSE;
}

// Возвращает строки "начало\tконец\tтекст\n" (время в сотых долях секунды) в UTF-8.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_uz_stenogramma_Whisper_nativeTranscribe(JNIEnv *env, jobject, jlong handle,
                                             jfloatArray samples, jstring language, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    std::vector<float> pcm = toVector(env, samples);
    const char *lang = env->GetStringUTFChars(language, nullptr);

    whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.n_threads = threads;
    wp.language = lang;
    wp.detect_language = false;
    wp.translate = false;
    wp.no_context = true;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_special = false;
    wp.print_timestamps = false;

    int rc = whisper_full(ctx, wp, pcm.data(), (int) pcm.size());
    env->ReleaseStringUTFChars(language, lang);
    if (rc != 0) return nullptr;

    std::string out;
    int n = whisper_full_n_segments(ctx);
    for (int i = 0; i < n; i++) {
        std::string text = whisper_full_get_segment_text(ctx, i);
        for (char &c : text) if (c == '\n' || c == '\t' || c == '\r') c = ' ';
        out += std::to_string((long long) whisper_full_get_segment_t0(ctx, i)) + "\t";
        out += std::to_string((long long) whisper_full_get_segment_t1(ctx, i)) + "\t";
        out += text + "\n";
    }
    jbyteArray result = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(result, 0, (jsize) out.size(),
                            reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

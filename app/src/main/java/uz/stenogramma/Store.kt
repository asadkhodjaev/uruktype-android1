package uz.stenogramma

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

object Store {
    private const val MAGIC = 0x67676d6c
    private const val EXCLUDED_SHA256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
    const val UZ_DOWNLOAD = "https://huggingface.co/murodulloh/notable-speech-models/resolve/main/ggml-uz-small-q5_1.bin"

    fun records(c: Context) = File(c.filesDir, "records").apply { mkdirs() }
    private fun models(c: Context) = File(c.filesDir, "models").apply { mkdirs() }
    fun whisperModel(c: Context, language: String): File {
        require(language == "ru" || language == "uz")
        return File(models(c), "$language.bin")
    }
    fun segmentationModel(c: Context) = File(models(c), "segmentation.onnx")
    fun embeddingModel(c: Context) = File(models(c), "embedding.onnx")
    fun textFor(wav: File) = File(wav.parentFile, wav.nameWithoutExtension + ".txt")

    fun isWhisperModel(file: File): Boolean = runCatching {
        file.length() > 1024 * 1024 && RandomAccessFile(file, "r").use {
            Integer.reverseBytes(it.readInt()) == MAGIC
        }
    }.getOrDefault(false)

    fun validateImport(file: File) {
        check(isWhisperModel(file)) { "Нужен полный файл модели Whisper в формате GGML (.bin), не GGUF и не safetensors." }
        // Reject precisely the previously bundled model, not other base fine-tunes.
        if (file.length() in 59_000_000L..61_000_000L) {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            val hash = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            check(hash != EXCLUDED_SHA256) { "Прежняя модель ggml-base-q5_1.bin исключена. Выберите другую модель." }
        }
    }

    fun missingModel(c: Context, language: String): String? {
        val ru = isWhisperModel(whisperModel(c, "ru"))
        val uz = isWhisperModel(whisperModel(c, "uz"))
        return when (language) {
            "ru" -> if (ru) null else "Загрузите модель русского языка (.bin)"
            "uz" -> if (uz) null else "Загрузите модель узбекского языка (.bin)"
            else -> if (ru && uz) null else "Для авторежима загрузите обе модели или выберите язык вручную"
        }
    }
}

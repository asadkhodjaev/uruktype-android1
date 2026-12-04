package uz.stenogramma

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

object Store {
    private const val MAGIC = 0x67676d6c
    private const val MODEL_ASSET = "default-whisper.bin"

    fun records(c: Context) = File(c.filesDir, "records").apply { mkdirs() }
    private fun models(c: Context) = File(c.filesDir, "models").apply { mkdirs() }
    fun whisperModel(c: Context) = File(models(c), "whisper.bin")
    private fun defaultModel(c: Context) = File(models(c), "default-whisper.bin")
    fun segmentationModel(c: Context) = File(models(c), "segmentation.onnx")
    fun embeddingModel(c: Context) = File(models(c), "embedding.onnx")
    fun textFor(wav: File) = File(wav.parentFile, wav.nameWithoutExtension + ".txt")

    fun isWhisperModel(file: File): Boolean = runCatching {
        file.length() > 1024 * 1024 && RandomAccessFile(file, "r").use {
            Integer.reverseBytes(it.readInt()) == MAGIC
        }
    }.getOrDefault(false)

    fun externalSelected(c: Context): Boolean =
        c.getSharedPreferences("models", Context.MODE_PRIVATE).getBoolean("external", false) &&
            isWhisperModel(whisperModel(c))

    fun selectExternal(c: Context, enabled: Boolean) {
        c.getSharedPreferences("models", Context.MODE_PRIVATE).edit().putBoolean("external", enabled).apply()
    }

    fun prepareWhisper(c: Context): File {
        if (externalSelected(c)) return whisperModel(c)
        val file = defaultModel(c)
        if (isWhisperModel(file)) return file
        val tmp = File(file.path + ".part")
        try {
            c.assets.open(MODEL_ASSET).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            check(isWhisperModel(tmp)) { "Встроенная модель повреждена, переустановите APK" }
            check(tmp.renameTo(file)) { "Не удалось сохранить модель: проверьте свободную память" }
            return file
        } finally {
            tmp.delete()
        }
    }
}

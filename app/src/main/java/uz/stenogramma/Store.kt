package uz.stenogramma

import android.content.Context
import java.io.File

object Store {
    fun records(c: Context) = File(c.filesDir, "records").apply { mkdirs() }
    private fun models(c: Context) = File(c.filesDir, "models").apply { mkdirs() }
    fun whisperModel(c: Context) = File(models(c), "whisper.bin")
    fun segmentationModel(c: Context) = File(models(c), "segmentation.onnx")
    fun embeddingModel(c: Context) = File(models(c), "embedding.onnx")
    fun textFor(wav: File) = File(wav.parentFile, wav.nameWithoutExtension + ".txt")
}

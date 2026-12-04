package uz.stenogramma

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File

/** Весь код, зависящий от sherpa-onnx, находится только здесь. */
object Diarizer {
    /** speakers <= 0: число говорящих определяется автоматически. */
    fun run(segmentation: File, embedding: File, samples: FloatArray, speakers: Int): List<Turn> {
        val config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = segmentation.absolutePath),
                numThreads = 4,
            ),
            embedding = SpeakerEmbeddingExtractorConfig(model = embedding.absolutePath, numThreads = 4),
            clustering = FastClusteringConfig(
                numClusters = if (speakers > 0) speakers else -1,
                threshold = 0.5f,
            ),
        )
        val engine = OfflineSpeakerDiarization(config = config)
        try {
            return engine.process(samples).map { Turn(it.start.toDouble(), it.end.toDouble(), it.speaker) }
        } finally {
            engine.release()
        }
    }
}

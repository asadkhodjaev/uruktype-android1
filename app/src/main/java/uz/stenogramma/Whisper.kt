package uz.stenogramma

object Whisper {
    init { System.loadLibrary("stt") }

    external fun nativeInit(path: String): Long
    external fun nativeFree(handle: Long)
    external fun nativeIsMultilingual(handle: Long): Boolean
    external fun nativeDetectRuUz(handle: Long, samples: FloatArray, threads: Int): String?
    external fun nativeProgress(): Int
    external fun nativeCancel()
    external fun nativeTranscribe(handle: Long, samples: FloatArray, language: String, threads: Int): ByteArray?
}

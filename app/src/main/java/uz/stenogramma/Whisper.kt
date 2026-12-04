package uz.stenogramma

object Whisper {
    init { System.loadLibrary("stt") }

    external fun nativeInit(path: String): Long
    external fun nativeFree(handle: Long)
    external fun nativeIsRussian(handle: Long, samples: FloatArray, threads: Int): Boolean
    external fun nativeTranscribe(handle: Long, samples: FloatArray, language: String, threads: Int): ByteArray?
}

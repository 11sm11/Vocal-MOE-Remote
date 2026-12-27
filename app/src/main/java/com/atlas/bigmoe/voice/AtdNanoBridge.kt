package com.atlas.bigmoe.voice

/**
 * Thin JNI bridge to the ONNX Runtime C API inside sherpa-onnx's bundled libonnxruntime.so.
 * Resolves OrtGetApiBase dynamically via dlsym so there is no duplicate libonnxruntime.so
 * and no ELF symbol-version mismatch.
 */
internal object AtdNanoBridge {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            System.loadLibrary("onnxruntime")
            System.loadLibrary("atd_nano_jni")
            loaded = true
        }
    }

    @JvmStatic
    external fun nativeCreate(modelPath: String, intraOpThreads: Int): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeRun(
        handle: Long,
        mel: FloatArray,
        botFeatures: FloatArray,
        aux: FloatArray,
        hiddenInOut: FloatArray,
        m0InOut: FloatArray,
        m1InOut: FloatArray,
        m2InOut: FloatArray,
        logitsOut: FloatArray,
    ): Boolean
}

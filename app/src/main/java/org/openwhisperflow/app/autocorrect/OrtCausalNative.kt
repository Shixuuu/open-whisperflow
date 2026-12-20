package org.openwhisperflow.app.autocorrect

import java.io.File
import java.util.concurrent.atomic.AtomicLong

object OrtCausalNative {
    @Volatile
    var isLibraryLoaded: Boolean = false
        private set

    init {
        isLibraryLoaded = try {
            System.loadLibrary("owf_ort_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun isAvailable(): Boolean = isLibraryLoaded && try {
        nativeIsAvailable()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic
    external fun nativeIsAvailable(): Boolean

    @JvmStatic
    external fun nativeCreate(
        modelPath: String,
        numThreads: Int,
    ): Long

    @JvmStatic
    external fun nativeGenerate(
        handle: Long,
        inputIds: LongArray,
        stopTokenIds: LongArray,
        maxNewTokens: Int,
    ): LongArray?

    @JvmStatic
    external fun nativeCancel(handle: Long)

    @JvmStatic
    external fun nativeRelease(handle: Long)
}

class OrtCausalRunner private constructor(
    private val handleRef: AtomicLong,
    private val stopTokenIds: LongArray,
) : Seq2SeqModelRunner {

    override fun generate(
        inputIds: LongArray,
        decoderStartTokenId: Long,
        eosTokenId: Long,
        maxNewTokens: Int,
    ): LongArray? {
        val handle = handleRef.get()
        if (handle == 0L) return null
        val stops = if (stopTokenIds.isNotEmpty()) stopTokenIds else longArrayOf(eosTokenId)
        return OrtCausalNative.nativeGenerate(
            handle = handle,
            inputIds = inputIds,
            stopTokenIds = stops,
            maxNewTokens = maxNewTokens,
        )
    }

    override fun cancel() {
        val handle = handleRef.get()
        if (handle != 0L) {
            OrtCausalNative.nativeCancel(handle)
        }
    }

    override fun release() {
        val handle = handleRef.getAndSet(0L)
        if (handle != 0L) {
            OrtCausalNative.nativeRelease(handle)
        }
    }

    companion object {
        fun load(
            modelFile: File,
            stopTokenIds: LongArray,
            numThreads: Int = 4,
        ): OrtCausalRunner {
            require(modelFile.isFile) { "Missing causal model file: ${modelFile.path}" }
            check(OrtCausalNative.isAvailable()) { "owf_ort_jni or libonnxruntime.so is unavailable" }
            val handle = OrtCausalNative.nativeCreate(
                modelPath = modelFile.absolutePath,
                numThreads = numThreads.coerceIn(1, 4),
            )
            check(handle != 0L) { "Failed to create ONNX Runtime causal session" }
            return OrtCausalRunner(
                handleRef = AtomicLong(handle),
                stopTokenIds = stopTokenIds,
            )
        }
    }
}

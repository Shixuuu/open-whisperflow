package org.openwhisperflow.app.autocorrect

import java.io.File
import java.util.concurrent.atomic.AtomicLong

interface Seq2SeqModelRunner {
    fun generate(
        inputIds: LongArray,
        decoderStartTokenId: Long,
        eosTokenId: Long,
        maxNewTokens: Int,
    ): LongArray?

    fun cancel()

    fun release()
}

object OrtT5Native {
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
        encoderPath: String,
        decoderPath: String,
        numThreads: Int,
    ): Long

    @JvmStatic
    external fun nativeGenerate(
        handle: Long,
        inputIds: LongArray,
        decoderStartTokenId: Long,
        eosTokenId: Long,
        maxNewTokens: Int,
    ): LongArray?

    @JvmStatic
    external fun nativeCancel(handle: Long)

    @JvmStatic
    external fun nativeRelease(handle: Long)
}

class OrtT5Runner private constructor(
    private val handleRef: AtomicLong,
) : Seq2SeqModelRunner {

    override fun generate(
        inputIds: LongArray,
        decoderStartTokenId: Long,
        eosTokenId: Long,
        maxNewTokens: Int,
    ): LongArray? {
        val handle = handleRef.get()
        if (handle == 0L) return null
        return OrtT5Native.nativeGenerate(
            handle = handle,
            inputIds = inputIds,
            decoderStartTokenId = decoderStartTokenId,
            eosTokenId = eosTokenId,
            maxNewTokens = maxNewTokens,
        )
    }

    override fun cancel() {
        val handle = handleRef.get()
        if (handle != 0L) {
            OrtT5Native.nativeCancel(handle)
        }
    }

    override fun release() {
        val handle = handleRef.getAndSet(0L)
        if (handle != 0L) {
            OrtT5Native.nativeRelease(handle)
        }
    }

    companion object {
        fun load(
            encoderFile: File,
            decoderFile: File,
            numThreads: Int = 2,
        ): OrtT5Runner {
            require(encoderFile.isFile) { "Missing encoder file: ${encoderFile.path}" }
            require(decoderFile.isFile) { "Missing decoder file: ${decoderFile.path}" }
            check(OrtT5Native.isAvailable()) { "owf_ort_jni or libonnxruntime.so is unavailable" }
            val handle = OrtT5Native.nativeCreate(
                encoderPath = encoderFile.absolutePath,
                decoderPath = decoderFile.absolutePath,
                numThreads = numThreads.coerceIn(1, 4),
            )
            check(handle != 0L) { "Failed to create ONNX Runtime T5 session" }
            return OrtT5Runner(AtomicLong(handle))
        }
    }
}

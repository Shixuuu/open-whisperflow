package org.openwhisperflow.app.system

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.ModelId

interface AudioCaptureSource {
    val audioMeter: StateFlow<AudioMeter>

    fun start(
        ringBuffer: FloatRingBuffer,
        onSpeechActivity: (active: Boolean) -> Unit,
        onError: (Throwable) -> Unit = {},
    ): Boolean

    fun stop()
}

data class AsrReadyInfo(
    val modelId: ModelId,
    val kind: EngineKind,
    val displayName: String? = null,
)

interface AsrSessionListener {
    fun onPartialTranscript(text: String, committedPrefix: String? = null)
    fun onEngineReady(info: AsrReadyInfo)
    fun onEngineFailed(modelId: ModelId, reason: String)
}

interface AsrSessionHost {
    suspend fun prewarmActiveModel(listener: AsrSessionListener): Result<AsrReadyInfo>
    suspend fun beginStream(
        ringBuffer: FloatRingBuffer,
        listener: AsrSessionListener,
    )
    suspend fun finalizeStream(): String
    suspend fun resetStream()
    suspend fun evict()
}

object NoOpAudioCaptureSource : AudioCaptureSource {
    private val meter = MutableStateFlow(AudioMeter())
    override val audioMeter: StateFlow<AudioMeter> = meter

    override fun start(
        ringBuffer: FloatRingBuffer,
        onSpeechActivity: (active: Boolean) -> Unit,
        onError: (Throwable) -> Unit,
    ): Boolean = false

    override fun stop() = Unit
}

object UnconfiguredAsrSessionHost : AsrSessionHost {
    private val defaultModelId = ModelId("cohere-nano-int8-official")

    override suspend fun prewarmActiveModel(listener: AsrSessionListener): Result<AsrReadyInfo> {
        val reason = "No ASR engine configured"
        listener.onEngineFailed(defaultModelId, reason)
        return Result.failure(IllegalStateException(reason))
    }

    override suspend fun beginStream(
        ringBuffer: FloatRingBuffer,
        listener: AsrSessionListener,
    ) = Unit

    override suspend fun finalizeStream(): String = ""

    override suspend fun resetStream() = Unit

    override suspend fun evict() = Unit
}

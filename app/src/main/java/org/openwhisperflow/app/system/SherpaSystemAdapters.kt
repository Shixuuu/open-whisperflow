package org.openwhisperflow.app.system

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.openwhisperflow.app.asr.AudioCaptureController
import org.openwhisperflow.app.asr.SherpaOnnxAsrEngine
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.InstalledModel
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.models.DefaultModelRepository

class SherpaAudioCaptureAdapter(
    private val controller: AudioCaptureController,
) : AudioCaptureSource {

    override val audioMeter: StateFlow<AudioMeter>
        get() = controller.audioMeter

    override fun start(
        ringBuffer: FloatRingBuffer,
        onSpeechActivity: (active: Boolean) -> Unit,
        onError: (Throwable) -> Unit,
    ): Boolean {
        if (ringBuffer !== controller.ringBuffer) {
            controller.resetBuffer()
        }
        return try {
            controller.start(
                onSpeechActivityChanged = { active, _ -> onSpeechActivity(active) },
                onError = onError,
            )
            true
        } catch (error: Throwable) {
            onError(error)
            false
        }
    }

    override fun stop() {
        controller.stop()
    }
}

class SherpaAsrSessionHost(
    private val engine: SherpaOnnxAsrEngine,
    private val modelRepository: DefaultModelRepository,
    private val audioMeter: StateFlow<AudioMeter>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val pumpIntervalMs: Long = STREAM_PUMP_INTERVAL_MS,
) : AsrSessionHost {

    private var pumpJob: Job? = null
    private var activeRingBuffer: FloatRingBuffer? = null

    override suspend fun prewarmActiveModel(listener: AsrSessionListener): Result<AsrReadyInfo> {
        val activeId = modelRepository.activeModelId.value
            ?: modelRepository.recommendedModel?.id
            ?: return Result.failure(IllegalStateException("No model available. Open Models to download Cohere Transcribe 2.0 Nano."))

        val spec = modelRepository.getModelSpec(activeId)
            ?: return Result.failure(IllegalStateException("Model metadata missing for ${activeId.value}"))
        val state = modelRepository.installedStates.value[activeId]
            ?: InstalledModelState.NotInstalled
        if (state !is InstalledModelState.Ready) {
            return Result.failure(IllegalStateException("Download ${spec.displayName} to start dictating"))
        }

        val installed = InstalledModel(spec = spec, state = state)
        return engine.prewarm(installed).map { prewarmed ->
            AsrReadyInfo(
                modelId = prewarmed.modelId,
                kind = prewarmed.kind,
                displayName = spec.displayName,
            )
        }
    }

    override suspend fun beginStream(
        ringBuffer: FloatRingBuffer,
        listener: AsrSessionListener,
    ) {
        pumpJob?.cancel()
        activeRingBuffer = ringBuffer
        engine.startSession()

        val openingSamples = ringBuffer.drainAll()
        if (openingSamples.isNotEmpty()) {
            emitUpdate(
                samples = openingSamples,
                isSpeechActive = audioMeter.value.isSpeechActive,
                listener = listener,
            )
        }

        pumpJob = scope.launch {
            while (isActive) {
                val chunk = ringBuffer.drainAll()
                if (chunk.isNotEmpty()) {
                    emitUpdate(
                        samples = chunk,
                        isSpeechActive = audioMeter.value.isSpeechActive,
                        listener = listener,
                    )
                }
                delay(pumpIntervalMs)
            }
        }
    }

    override suspend fun finalizeStream(): String {
        pumpJob?.cancel()
        pumpJob = null
        val tail = activeRingBuffer?.drainAll() ?: FloatArray(0)
        activeRingBuffer = null
        if (tail.isNotEmpty()) {
            engine.acceptAudioAsync(
                samples = tail,
                sampleRate = AUDIO_SAMPLE_RATE_HZ,
                isSpeechActive = audioMeter.value.isSpeechActive,
            )
        }
        return engine.flushFinal()
    }

    override suspend fun resetStream() {
        pumpJob?.cancel()
        pumpJob = null
        activeRingBuffer = null
        engine.resetSession()
    }

    override suspend fun evict() {
        pumpJob?.cancel()
        pumpJob = null
        activeRingBuffer = null
        engine.evict()
    }

    private suspend fun emitUpdate(
        samples: FloatArray,
        isSpeechActive: Boolean,
        listener: AsrSessionListener,
    ) {
        val update = engine.acceptAudioAsync(
            samples = samples,
            sampleRate = AUDIO_SAMPLE_RATE_HZ,
            isSpeechActive = isSpeechActive,
        ) ?: return
        val committed = if (engine.kind == EngineKind.ONLINE_TRANSDUCER) {
            null
        } else {
            update.committedPrefix
        }
        listener.onPartialTranscript(
            text = update.fullText,
            committedPrefix = committed,
        )
    }

    companion object {
        private const val STREAM_PUMP_INTERVAL_MS = 40L
    }
}

package org.openwhisperflow.app.system

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DictationEffect
import org.openwhisperflow.app.core.DictationEvent
import org.openwhisperflow.app.core.DictationMachineState
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.DictationStateMachine
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.OverlayBridge
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.TextInjector
import org.openwhisperflow.app.core.TriggerSource

class DictationCoordinator(
    @Volatile private var asrHost: AsrSessionHost,
    @Volatile private var audioCapture: AudioCaptureSource,
    private val textInjector: TextInjector,
    private val ringBuffer: FloatRingBuffer = FloatRingBuffer(),
    private val clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val silenceTickIntervalMs: Long = SILENCE_TICK_INTERVAL_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + mainDispatcher),
    private val isReducedMotion: () -> Boolean = { false },
    private val onShowOverlay: () -> Unit = {},
    private val onHideOverlay: () -> Unit = {},
) : OverlayBridge, AsrSessionListener {

    private val stateMachine = DictationStateMachine(clock = clock)

    private val _uiState = MutableStateFlow(
        OverlayUiState(
            session = stateMachine.state.session,
            engine = stateMachine.state.engine,
            activeModelName = null,
            isReducedMotion = isReducedMotion(),
        ),
    )
    override val uiState: StateFlow<OverlayUiState> = _uiState.asStateFlow()

    private val _audioMeter = MutableStateFlow(AudioMeter())
    override val audioMeter: StateFlow<AudioMeter> = _audioMeter.asStateFlow()

    private var activeModelName: String? = null
    private var silenceTickerJob: Job? = null
    private var settleJob: Job? = null
    private var meterJob: Job? = null
    private var prewarmJob: Job? = null
    private var captureActive: Boolean = false
    private var sessionActiveGeneration: Long = 0L

    val currentState: DictationMachineState
        get() = stateMachine.state

    fun updateDependencies(
        asrHost: AsrSessionHost = this.asrHost,
        audioCapture: AudioCaptureSource = this.audioCapture,
    ) {
        this.asrHost = asrHost
        this.audioCapture = audioCapture
    }

    fun setActiveModelName(name: String?) {
        activeModelName = name
        publishUiState()
    }

    fun prewarmActiveModel(modelId: ModelId = DEFAULT_MODEL_ID) {
        if (stateMachine.state.engine is EngineState.Prewarmed &&
            (stateMachine.state.engine as EngineState.Prewarmed).modelId == modelId
        ) {
            return
        }
        if (prewarmJob?.isActive == true) return
        scope.launch(mainDispatcher) {
            dispatchInternal(DictationEvent.EngineWarmStarted(modelId))
            prewarmJob = launch(mainDispatcher) {
                val result = asrHost.prewarmActiveModel(this@DictationCoordinator)
                result.onSuccess { info ->
                    activeModelName = info.displayName ?: activeModelName
                    dispatchInternal(DictationEvent.EngineReady(info.modelId, info.kind))
                }.onFailure { err ->
                    dispatchInternal(
                        DictationEvent.EngineFailed(
                            modelId = modelId,
                            reason = err.message ?: "Model failed to load",
                        ),
                    )
                }
            }
        }
    }

    fun evictEngine() {
        scope.launch(mainDispatcher) {
            prewarmJob?.cancel()
            prewarmJob = null
            asrHost.evict()
            dispatchInternal(DictationEvent.EngineEvicted)
        }
    }

    fun startSession(source: TriggerSource) {
        scope.launch(mainDispatcher) {
            dispatchInternal(DictationEvent.Triggered(source, clock.nowMs()))
        }
    }

    fun sendNow() {
        onEvent(DictationEvent.SendPressed)
    }

    fun cancelSession() {
        onEvent(DictationEvent.CancelPressed)
    }

    fun onSystemDismissed() {
        onEvent(DictationEvent.SystemDismissed)
    }

    override fun onEvent(event: DictationEvent) {
        scope.launch(mainDispatcher) {
            dispatchInternal(event)
        }
    }

    override fun show() {
        onShowOverlay()
    }

    override fun hide() {
        onHideOverlay()
    }

    override fun onPartialTranscript(text: String, committedPrefix: String?) {
        onEvent(
            DictationEvent.PartialTranscript(
                text = text,
                nowMs = clock.nowMs(),
                committedPrefix = committedPrefix,
            ),
        )
    }

    override fun onEngineReady(info: AsrReadyInfo) {
        scope.launch(mainDispatcher) {
            activeModelName = info.displayName ?: activeModelName
            dispatchInternal(DictationEvent.EngineReady(info.modelId, info.kind))
        }
    }

    override fun onEngineFailed(modelId: ModelId, reason: String) {
        scope.launch(mainDispatcher) {
            dispatchInternal(DictationEvent.EngineFailed(modelId, reason))
        }
    }

    private fun dispatchInternal(event: DictationEvent) {
        val effects = stateMachine.dispatch(event)
        publishUiState()
        effects.forEach(::executeEffect)
    }

    private fun executeEffect(effect: DictationEffect) {
        when (effect) {
            DictationEffect.StartAudioRingBuffer -> startAudioCaptureImmediately()
            DictationEffect.StopAudioCapture -> stopAudioCapture()
            DictationEffect.EnsureEngineWarm -> prewarmActiveModel()
            is DictationEffect.BeginAsrStream -> beginAsrStream(effect.drainBufferedAudio)
            DictationEffect.FinalizeAsrStream -> finalizeAsrStream()
            is DictationEffect.DeliverText -> deliverText(effect.text)
            DictationEffect.ResetAsrStream -> resetAsrStream()
            DictationEffect.ShowOverlay -> onShowOverlay()
            DictationEffect.HideOverlay -> {
                settleJob?.cancel()
                settleJob = null
                stopSilenceTicker()
                stopMeterMirroring()
                onHideOverlay()
            }
            is DictationEffect.ScheduleSettleDismiss -> scheduleSettleDismiss(effect.delayMs)
        }
    }

    private fun startAudioCaptureImmediately() {
        settleJob?.cancel()
        settleJob = null
        sessionActiveGeneration += 1L
        val generation = sessionActiveGeneration
        ringBuffer.clear()
        val started = audioCapture.start(
            ringBuffer = ringBuffer,
            onSpeechActivity = { active ->
                scope.launch(mainDispatcher) {
                    if (generation == sessionActiveGeneration) {
                        dispatchInternal(DictationEvent.SpeechActivity(active, clock.nowMs()))
                    }
                }
            },
            onError = { error ->
                scope.launch(mainDispatcher) {
                    if (generation == sessionActiveGeneration) {
                        dispatchInternal(
                            DictationEvent.EngineFailed(
                                modelId = activeEngineModelId(),
                                reason = error.message ?: "Microphone capture failed",
                            ),
                        )
                    }
                }
            },
        )
        captureActive = started
        startMeterMirroring()
        if (started) {
            dispatchInternal(DictationEvent.CaptureReady(clock.nowMs()))
        } else {
            dispatchInternal(
                DictationEvent.EngineFailed(
                    modelId = activeEngineModelId(),
                    reason = "Microphone permission required",
                ),
            )
        }
    }

    private fun stopAudioCapture() {
        if (captureActive) {
            captureActive = false
            audioCapture.stop()
        }
        stopMeterMirroring()
        stopSilenceTicker()
    }

    private fun beginAsrStream(drainBufferedAudio: Boolean) {
        startSilenceTicker()
        val generation = sessionActiveGeneration
        scope.launch(mainDispatcher) {
            if (!drainBufferedAudio) {
                ringBuffer.clear()
            }
            if (generation == sessionActiveGeneration && stateMachine.state.session is DictationState.Listening) {
                asrHost.beginStream(ringBuffer, this@DictationCoordinator)
            }
        }
    }

    private fun finalizeAsrStream() {
        val generation = sessionActiveGeneration
        stopSilenceTicker()
        scope.launch(mainDispatcher) {
            val finalText = try {
                asrHost.finalizeStream()
            } catch (_: Throwable) {
                (stateMachine.state.session as? DictationState.Finalizing)?.transcript?.rawText.orEmpty()
            }
            if (generation == sessionActiveGeneration) {
                dispatchInternal(DictationEvent.FinalTranscriptReady(finalText))
            }
        }
    }

    private fun deliverText(text: String) {
        val generation = sessionActiveGeneration
        scope.launch(mainDispatcher) {
            val result = try {
                textInjector.deliver(text)
            } catch (_: Throwable) {
                org.openwhisperflow.app.core.DeliveryResult(
                    mode = DeliveryMode.CLIPBOARD_FALLBACK,
                    message = "Copied — paste anywhere",
                )
            }
            if (generation == sessionActiveGeneration) {
                dispatchInternal(
                    DictationEvent.DeliveryFinished(
                        mode = result.mode,
                        message = result.message,
                        nowMs = clock.nowMs(),
                    ),
                )
            }
        }
    }

    private fun resetAsrStream() {
        sessionActiveGeneration += 1L
        ringBuffer.clear()
        stopSilenceTicker()
        scope.launch(mainDispatcher) {
            asrHost.resetStream()
        }
    }

    private fun startSilenceTicker() {
        silenceTickerJob?.cancel()
        silenceTickerJob = scope.launch(mainDispatcher) {
            while (isActive && stateMachine.state.session is DictationState.Listening) {
                delay(silenceTickIntervalMs)
                if (stateMachine.state.session is DictationState.Listening) {
                    dispatchInternal(DictationEvent.SilenceTick(clock.nowMs()))
                }
            }
        }
    }

    private fun stopSilenceTicker() {
        silenceTickerJob?.cancel()
        silenceTickerJob = null
    }

    private fun startMeterMirroring() {
        meterJob?.cancel()
        meterJob = scope.launch(mainDispatcher) {
            audioCapture.audioMeter.collect { meter ->
                _audioMeter.value = meter
            }
        }
    }

    private fun stopMeterMirroring() {
        meterJob?.cancel()
        meterJob = null
        _audioMeter.value = AudioMeter()
    }

    private fun scheduleSettleDismiss(delayMs: Long) {
        settleJob?.cancel()
        settleJob = scope.launch(mainDispatcher) {
            delay(delayMs)
            dispatchInternal(DictationEvent.SettleElapsed(clock.nowMs()))
        }
    }

    private fun activeEngineModelId(): ModelId = when (val engine = stateMachine.state.engine) {
        is EngineState.Warming -> engine.modelId
        is EngineState.Prewarmed -> engine.modelId
        is EngineState.Failed -> engine.modelId
        EngineState.Cold -> DEFAULT_MODEL_ID
    }

    private fun publishUiState() {
        _uiState.value = OverlayUiState(
            session = stateMachine.state.session,
            engine = stateMachine.state.engine,
            activeModelName = activeModelName,
            isReducedMotion = isReducedMotion(),
        )
    }

    companion object {
        const val SILENCE_TICK_INTERVAL_MS = 100L
        val DEFAULT_MODEL_ID = ModelId("cohere-nano-int4")
    }
}

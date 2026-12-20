package org.openwhisperflow.app.core

sealed interface DictationEvent {
    data class EngineWarmStarted(val modelId: ModelId) : DictationEvent
    data class EngineReady(val modelId: ModelId, val kind: EngineKind) : DictationEvent
    data class EngineFailed(val modelId: ModelId, val reason: String) : DictationEvent
    data object EngineEvicted : DictationEvent

    data class Triggered(val source: TriggerSource, val nowMs: Long) : DictationEvent
    data class CaptureReady(val nowMs: Long) : DictationEvent
    data class PartialTranscript(
        val text: String,
        val nowMs: Long,
        val committedPrefix: String? = null,
    ) : DictationEvent
    data class SpeechActivity(val active: Boolean, val nowMs: Long) : DictationEvent
    data class SilenceTick(val nowMs: Long) : DictationEvent
    data object BeginEdit : DictationEvent
    data class UpdateDraft(val text: String) : DictationEvent
    data object SendPressed : DictationEvent
    data object CancelPressed : DictationEvent
    data object SystemDismissed : DictationEvent
    data class FinalTranscriptReady(val text: String) : DictationEvent
    data class DeliveryFinished(
        val mode: DeliveryMode,
        val message: String?,
        val nowMs: Long,
    ) : DictationEvent
    data class SettleElapsed(val nowMs: Long) : DictationEvent
    data class SetSilenceTimeout(val timeoutMs: Long) : DictationEvent
}

sealed interface DictationEffect {
    data object StartAudioRingBuffer : DictationEffect
    data object StopAudioCapture : DictationEffect
    data object EnsureEngineWarm : DictationEffect
    data class BeginAsrStream(val drainBufferedAudio: Boolean) : DictationEffect
    data object FinalizeAsrStream : DictationEffect
    data class DeliverText(val text: String) : DictationEffect
    data object ResetAsrStream : DictationEffect
    data object ShowOverlay : DictationEffect
    data object HideOverlay : DictationEffect
    data class ScheduleSettleDismiss(val delayMs: Long) : DictationEffect
}

data class ReduceResult(
    val state: DictationMachineState,
    val effects: List<DictationEffect>,
)

object DictationReducer {
    fun reduce(
        current: DictationMachineState,
        event: DictationEvent,
    ): ReduceResult = when (event) {
        is DictationEvent.EngineWarmStarted -> handleEngineWarmStarted(current, event)
        is DictationEvent.EngineReady -> handleEngineReady(current, event)
        is DictationEvent.EngineFailed -> handleEngineFailed(current, event)
        DictationEvent.EngineEvicted -> handleEngineEvicted(current)
        is DictationEvent.Triggered -> handleTriggered(current, event)
        is DictationEvent.CaptureReady -> handleCaptureReady(current, event)
        is DictationEvent.PartialTranscript -> handlePartialTranscript(current, event)
        is DictationEvent.SpeechActivity -> handleSpeechActivity(current, event)
        is DictationEvent.SilenceTick -> handleSilenceTick(current, event)
        DictationEvent.BeginEdit -> handleBeginEdit(current)
        is DictationEvent.UpdateDraft -> handleUpdateDraft(current, event)
        DictationEvent.SendPressed -> handleSendPressed(current)
        DictationEvent.CancelPressed,
        DictationEvent.SystemDismissed,
        -> handleCancel(current)
        is DictationEvent.FinalTranscriptReady -> handleFinalTranscriptReady(current, event)
        is DictationEvent.DeliveryFinished -> handleDeliveryFinished(current, event)
        is DictationEvent.SettleElapsed -> handleSettleElapsed(current, event)
        is DictationEvent.SetSilenceTimeout -> handleSetSilenceTimeout(current, event)
    }

    private fun handleEngineWarmStarted(
        current: DictationMachineState,
        event: DictationEvent.EngineWarmStarted,
    ): ReduceResult {
        val nextEngine = if (
            current.engine is EngineState.Prewarmed && current.engine.modelId == event.modelId
        ) {
            current.engine
        } else {
            EngineState.Warming(event.modelId)
        }
        return ReduceResult(current.copy(engine = nextEngine), emptyList())
    }

    private fun handleEngineReady(
        current: DictationMachineState,
        event: DictationEvent.EngineReady,
    ): ReduceResult {
        val nextEngine = EngineState.Prewarmed(event.modelId, event.kind)
        val session = current.session
        return if (session is DictationState.Armed && session.captureReady) {
            ReduceResult(
                state = current.copy(
                    engine = nextEngine,
                    session = DictationState.Listening(
                        trigger = session.trigger,
                        startedAtMs = session.armedAtMs,
                        transcript = StreamingTranscript(),
                        silence = SilenceCountdown(timeoutMs = current.silenceTimeoutMs),
                    ),
                ),
                effects = listOf(DictationEffect.BeginAsrStream(drainBufferedAudio = true)),
            )
        } else {
            ReduceResult(current.copy(engine = nextEngine), emptyList())
        }
    }

    private fun handleEngineFailed(
        current: DictationMachineState,
        event: DictationEvent.EngineFailed,
    ): ReduceResult {
        val nextEngine = EngineState.Failed(event.modelId, event.reason)
        val errorMessage = event.reason.ifBlank { "Model failed to load" }
        return when (val session = current.session) {
            is DictationState.Armed -> ReduceResult(
                state = DictationMachineState(
                    engine = nextEngine,
                    session = DictationState.Settling(
                        mode = DeliveryMode.EMPTY_DISMISS,
                        message = errorMessage,
                        dismissAtMs = session.armedAtMs + SETTLE_DISMISS_DELAY_MS,
                    ),
                ),
                effects = listOf(
                    DictationEffect.StopAudioCapture,
                    DictationEffect.ResetAsrStream,
                    DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS),
                ),
            )
            is DictationState.Listening -> ReduceResult(
                state = DictationMachineState(
                    engine = nextEngine,
                    session = DictationState.Settling(
                        mode = DeliveryMode.EMPTY_DISMISS,
                        message = errorMessage,
                        dismissAtMs = session.lastActivityAtMs + SETTLE_DISMISS_DELAY_MS,
                    ),
                ),
                effects = listOf(
                    DictationEffect.StopAudioCapture,
                    DictationEffect.ResetAsrStream,
                    DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS),
                ),
            )
            else -> ReduceResult(current.copy(engine = nextEngine), emptyList())
        }
    }

    private fun handleEngineEvicted(current: DictationMachineState): ReduceResult {
        val nextState = current.copy(engine = EngineState.Cold)
        val effects = if (current.session is DictationState.Armed) {
            listOf(DictationEffect.EnsureEngineWarm)
        } else {
            emptyList()
        }
        return ReduceResult(nextState, effects)
    }

    private fun handleTriggered(
        current: DictationMachineState,
        event: DictationEvent.Triggered,
    ): ReduceResult {
        if (current.session !is DictationState.Idle) {
            return ReduceResult(current, emptyList())
        }
        val effects = buildList {
            add(DictationEffect.StartAudioRingBuffer)
            if (current.engine !is EngineState.Prewarmed && current.engine !is EngineState.Warming) {
                add(DictationEffect.EnsureEngineWarm)
            }
            add(DictationEffect.ShowOverlay)
        }
        return ReduceResult(
            state = current.copy(
                session = DictationState.Armed(
                    trigger = event.source,
                    armedAtMs = event.nowMs,
                    captureReady = false,
                ),
            ),
            effects = effects,
        )
    }

    private fun handleCaptureReady(
        current: DictationMachineState,
        event: DictationEvent.CaptureReady,
    ): ReduceResult {
        val session = current.session as? DictationState.Armed ?: return ReduceResult(current, emptyList())
        return if (current.engine is EngineState.Prewarmed) {
            ReduceResult(
                state = current.copy(
                    session = DictationState.Listening(
                        trigger = session.trigger,
                        startedAtMs = event.nowMs,
                        transcript = StreamingTranscript(),
                        silence = SilenceCountdown(timeoutMs = current.silenceTimeoutMs),
                    ),
                ),
                effects = listOf(DictationEffect.BeginAsrStream(drainBufferedAudio = true)),
            )
        } else {
            ReduceResult(
                state = current.copy(session = session.copy(captureReady = true)),
                effects = emptyList(),
            )
        }
    }

    private fun handlePartialTranscript(
        current: DictationMachineState,
        event: DictationEvent.PartialTranscript,
    ): ReduceResult {
        val session = current.session as? DictationState.Listening ?: return ReduceResult(current, emptyList())
        val committedPrefix = event.committedPrefix?.trim().orEmpty()
        val normalized = event.text.trim()
        if (normalized.isEmpty() && committedPrefix.isEmpty()) {
            return ReduceResult(current, emptyList())
        }
        val updatedTranscript = if (event.committedPrefix != null) {
            val tail = when {
                committedPrefix.isEmpty() -> normalized
                normalized == committedPrefix -> ""
                normalized.startsWith("$committedPrefix ") -> normalized.removePrefix(committedPrefix).trimStart()
                else -> normalized
            }
            StreamingTranscriptDiff.diffWindowed(
                previous = session.transcript,
                committedText = committedPrefix,
                partialTail = tail,
                nowMs = event.nowMs,
            )
        } else {
            StreamingTranscriptDiff.diff(
                previous = session.transcript,
                incomingText = normalized,
                nowMs = event.nowMs,
            )
        }
        val changed = updatedTranscript.rawText != session.transcript.rawText
        val nextSilence = if (changed) {
            SilenceTracker.onActivity(session.silence, arm = true)
        } else {
            session.silence
        }
        val nextLastActivity = if (changed) maxOf(session.lastActivityAtMs, event.nowMs) else session.lastActivityAtMs
        return ReduceResult(
            state = current.copy(
                session = session.copy(
                    transcript = updatedTranscript,
                    silence = nextSilence,
                    lastActivityAtMs = nextLastActivity,
                ),
            ),
            effects = emptyList(),
        )
    }

    private fun handleSpeechActivity(
        current: DictationMachineState,
        event: DictationEvent.SpeechActivity,
    ): ReduceResult {
        val session = current.session as? DictationState.Listening ?: return ReduceResult(current, emptyList())
        val nextSilence = if (event.active) {
            SilenceTracker.onActivity(session.silence, arm = true)
        } else {
            session.silence.copy(elapsedSilenceMs = 0L)
        }
        val nextLastActivity = if (event.active || session.isSpeechActive) {
            maxOf(session.lastActivityAtMs, event.nowMs)
        } else {
            session.lastActivityAtMs
        }
        return ReduceResult(
            state = current.copy(
                session = session.copy(
                    silence = nextSilence,
                    lastActivityAtMs = nextLastActivity,
                    isSpeechActive = event.active,
                ),
            ),
            effects = emptyList(),
        )
    }

    private fun handleSilenceTick(
        current: DictationMachineState,
        event: DictationEvent.SilenceTick,
    ): ReduceResult {
        val session = current.session as? DictationState.Listening ?: return ReduceResult(current, emptyList())
        val updatedSilence = SilenceTracker.tick(
            countdown = session.silence,
            lastActivityAtMs = session.lastActivityAtMs,
            nowMs = event.nowMs,
            isSpeechActive = session.isSpeechActive,
        )
        val hasTranscript = !session.transcript.isEmpty
        return when {
            SilenceTracker.shouldAutoSend(updatedSilence, hasTranscript) -> ReduceResult(
                state = current.copy(
                    session = DictationState.Finalizing(
                        transcript = session.transcript,
                        reason = FlushReason.SILENCE_TIMEOUT,
                    ),
                ),
                effects = listOf(
                    DictationEffect.StopAudioCapture,
                    DictationEffect.FinalizeAsrStream,
                ),
            )
            SilenceTracker.shouldDismissEmpty(updatedSilence, hasTranscript) -> ReduceResult(
                state = current.copy(session = DictationState.Idle),
                effects = listOf(
                    DictationEffect.StopAudioCapture,
                    DictationEffect.ResetAsrStream,
                    DictationEffect.HideOverlay,
                ),
            )
            else -> ReduceResult(
                state = current.copy(
                    session = session.copy(
                        silence = updatedSilence,
                        lastActivityAtMs = if (session.isSpeechActive) {
                            maxOf(session.lastActivityAtMs, event.nowMs)
                        } else {
                            session.lastActivityAtMs
                        },
                    ),
                ),
                effects = emptyList(),
            )
        }
    }

    private fun handleBeginEdit(current: DictationMachineState): ReduceResult {
        val session = current.session as? DictationState.Listening ?: return ReduceResult(current, emptyList())
        return ReduceResult(
            state = current.copy(
                session = DictationState.Editing(draftText = session.transcript.rawText),
            ),
            effects = listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
            ),
        )
    }

    private fun handleUpdateDraft(
        current: DictationMachineState,
        event: DictationEvent.UpdateDraft,
    ): ReduceResult {
        val session = current.session as? DictationState.Editing ?: return ReduceResult(current, emptyList())
        if (session.draftText == event.text) {
            return ReduceResult(current, emptyList())
        }
        return ReduceResult(
            state = current.copy(session = session.copy(draftText = event.text)),
            effects = emptyList(),
        )
    }

    private fun handleSendPressed(current: DictationMachineState): ReduceResult = when (val session = current.session) {
        is DictationState.Listening -> {
            if (session.transcript.isEmpty && !session.silence.armed && !session.isSpeechActive) {
                ReduceResult(
                    state = current.copy(session = DictationState.Idle),
                    effects = listOf(
                        DictationEffect.StopAudioCapture,
                        DictationEffect.ResetAsrStream,
                        DictationEffect.HideOverlay,
                    ),
                )
            } else {
                ReduceResult(
                    state = current.copy(
                        session = DictationState.Finalizing(
                            transcript = session.transcript,
                            reason = FlushReason.USER_SEND,
                        ),
                    ),
                    effects = listOf(
                        DictationEffect.StopAudioCapture,
                        DictationEffect.FinalizeAsrStream,
                    ),
                )
            }
        }
        is DictationState.Editing -> {
            val trimmed = session.draftText.trim()
            if (trimmed.isEmpty()) {
                ReduceResult(
                    state = current.copy(session = DictationState.Idle),
                    effects = listOf(
                        DictationEffect.ResetAsrStream,
                        DictationEffect.HideOverlay,
                    ),
                )
            } else {
                ReduceResult(
                    state = current.copy(session = DictationState.Injecting(text = trimmed)),
                    effects = listOf(DictationEffect.DeliverText(trimmed)),
                )
            }
        }
        else -> ReduceResult(current, emptyList())
    }

    private fun handleCancel(current: DictationMachineState): ReduceResult = when (current.session) {
        is DictationState.Armed,
        is DictationState.Listening,
        is DictationState.Editing,
        is DictationState.Finalizing,
        -> ReduceResult(
            state = current.copy(session = DictationState.Idle),
            effects = listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.HideOverlay,
            ),
        )
        is DictationState.Settling -> ReduceResult(
            state = current.copy(session = DictationState.Idle),
            effects = listOf(DictationEffect.HideOverlay),
        )
        DictationState.Idle,
        is DictationState.Injecting,
        -> ReduceResult(current, emptyList())
    }

    private fun handleFinalTranscriptReady(
        current: DictationMachineState,
        event: DictationEvent.FinalTranscriptReady,
    ): ReduceResult {
        if (current.session !is DictationState.Finalizing) {
            return ReduceResult(current, emptyList())
        }
        val trimmed = event.text.trim()
        return if (trimmed.isEmpty()) {
            ReduceResult(
                state = current.copy(session = DictationState.Idle),
                effects = listOf(
                    DictationEffect.ResetAsrStream,
                    DictationEffect.HideOverlay,
                ),
            )
        } else {
            ReduceResult(
                state = current.copy(session = DictationState.Injecting(text = trimmed)),
                effects = listOf(DictationEffect.DeliverText(trimmed)),
            )
        }
    }

    private fun handleDeliveryFinished(
        current: DictationMachineState,
        event: DictationEvent.DeliveryFinished,
    ): ReduceResult {
        if (current.session !is DictationState.Injecting) {
            return ReduceResult(current, emptyList())
        }
        return ReduceResult(
            state = current.copy(
                session = DictationState.Settling(
                    mode = event.mode,
                    message = event.message,
                    dismissAtMs = event.nowMs + SETTLE_DISMISS_DELAY_MS,
                ),
            ),
            effects = listOf(
                DictationEffect.ResetAsrStream,
                DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS),
            ),
        )
    }

    private fun handleSettleElapsed(
        current: DictationMachineState,
        event: DictationEvent.SettleElapsed,
    ): ReduceResult {
        val session = current.session as? DictationState.Settling ?: return ReduceResult(current, emptyList())
        if (event.nowMs < session.dismissAtMs) {
            return ReduceResult(current, emptyList())
        }
        return ReduceResult(
            state = current.copy(session = DictationState.Idle),
            effects = listOf(DictationEffect.HideOverlay),
        )
    }

    private fun handleSetSilenceTimeout(
        current: DictationMachineState,
        event: DictationEvent.SetSilenceTimeout,
    ): ReduceResult {
        val clamped = event.timeoutMs.coerceIn(MIN_SILENCE_TIMEOUT_MS, MAX_SILENCE_TIMEOUT_MS)
        val nextSession = when (val session = current.session) {
            is DictationState.Listening -> session.copy(
                silence = session.silence.copy(timeoutMs = clamped),
            )
            else -> session
        }
        return ReduceResult(
            state = current.copy(
                session = nextSession,
                silenceTimeoutMs = clamped,
            ),
            effects = emptyList(),
        )
    }
}

class DictationStateMachine(
    initialState: DictationMachineState = DictationMachineState(),
    private val clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
) {
    var state: DictationMachineState = initialState
        private set

    fun dispatch(event: DictationEvent): List<DictationEffect> {
        val result = DictationReducer.reduce(state, event)
        state = result.state
        return result.effects
    }

    fun trigger(source: TriggerSource): List<DictationEffect> =
        dispatch(DictationEvent.Triggered(source, clock.nowMs()))

    fun captureReady(): List<DictationEffect> =
        dispatch(DictationEvent.CaptureReady(clock.nowMs()))

    fun partialTranscript(text: String, committedPrefix: String? = null): List<DictationEffect> =
        dispatch(DictationEvent.PartialTranscript(text, clock.nowMs(), committedPrefix))

    fun speechActivity(active: Boolean): List<DictationEffect> =
        dispatch(DictationEvent.SpeechActivity(active, clock.nowMs()))

    fun silenceTick(): List<DictationEffect> =
        dispatch(DictationEvent.SilenceTick(clock.nowMs()))

    fun beginEdit(): List<DictationEffect> =
        dispatch(DictationEvent.BeginEdit)

    fun updateDraft(text: String): List<DictationEffect> =
        dispatch(DictationEvent.UpdateDraft(text))

    fun deliveryFinished(mode: DeliveryMode, message: String? = null): List<DictationEffect> =
        dispatch(DictationEvent.DeliveryFinished(mode, message, clock.nowMs()))

    fun settleElapsed(): List<DictationEffect> =
        dispatch(DictationEvent.SettleElapsed(clock.nowMs()))

    fun setSilenceTimeoutMs(timeoutMs: Long): List<DictationEffect> =
        dispatch(DictationEvent.SetSilenceTimeout(timeoutMs))
}

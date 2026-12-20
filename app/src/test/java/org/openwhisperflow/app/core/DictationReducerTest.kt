package org.openwhisperflow.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationReducerTest {
    private val cohereId = ModelId("cohere-nano-int4")

    private fun prewarmedState() = DictationMachineState(
        engine = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
        session = DictationState.Idle,
    )

    private fun listeningState(
        startedAtMs: Long = 1_000L,
        engine: EngineState = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
    ): DictationMachineState {
        val afterTrigger = DictationReducer.reduce(
            DictationMachineState(engine = engine),
            DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, startedAtMs),
        ).state
        return DictationReducer.reduce(
            afterTrigger,
            DictationEvent.CaptureReady(startedAtMs + 10L),
        ).state
    }

    @Test
    fun prewarmedTriggerStartsRingBufferFirstWithoutRewarming() {
        val result = DictationReducer.reduce(
            prewarmedState(),
            DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, 1_000L),
        )

        assertEquals(
            DictationState.Armed(TriggerSource.VOICE_ASSISTANT, 1_000L, captureReady = false),
            result.state.session,
        )
        assertEquals(
            listOf(DictationEffect.StartAudioRingBuffer, DictationEffect.ShowOverlay),
            result.effects,
        )
    }

    @Test
    fun coldTriggerStartsRingBufferAndRequestsWarm() {
        val result = DictationReducer.reduce(
            DictationMachineState(),
            DictationEvent.Triggered(TriggerSource.IN_APP_TEST, 500L),
        )

        assertEquals(
            listOf(
                DictationEffect.StartAudioRingBuffer,
                DictationEffect.EnsureEngineWarm,
                DictationEffect.ShowOverlay,
            ),
            result.effects,
        )
        assertTrue(result.state.session is DictationState.Armed)
    }

    @Test
    fun warmingEngineBuffersCaptureThenDrainsWhenEngineReady() {
        var state = DictationMachineState(engine = EngineState.Warming(cohereId))
        val triggered = DictationReducer.reduce(state, DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, 100L))
        assertEquals(
            listOf(DictationEffect.StartAudioRingBuffer, DictationEffect.ShowOverlay),
            triggered.effects,
        )
        state = triggered.state

        val captureReady = DictationReducer.reduce(state, DictationEvent.CaptureReady(120L))
        assertEquals(
            DictationState.Armed(TriggerSource.VOICE_ASSISTANT, 100L, captureReady = true),
            captureReady.state.session,
        )
        assertTrue(captureReady.effects.isEmpty())
        state = captureReady.state

        val engineReady = DictationReducer.reduce(
            state,
            DictationEvent.EngineReady(cohereId, EngineKind.OFFLINE_COHERE),
        )
        assertEquals(EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE), engineReady.state.engine)
        assertTrue(engineReady.state.session is DictationState.Listening)
        assertEquals(
            listOf(DictationEffect.BeginAsrStream(drainBufferedAudio = true)),
            engineReady.effects,
        )
    }

    @Test
    fun engineReadyBeforeCaptureReadyWaitsForCaptureReady() {
        var state = DictationReducer.reduce(
            DictationMachineState(engine = EngineState.Warming(cohereId)),
            DictationEvent.Triggered(TriggerSource.ASSIST_FALLBACK, 100L),
        ).state

        val engineReady = DictationReducer.reduce(
            state,
            DictationEvent.EngineReady(cohereId, EngineKind.OFFLINE_COHERE),
        )
        assertTrue(engineReady.state.session is DictationState.Armed)
        assertTrue(engineReady.effects.isEmpty())
        state = engineReady.state

        val captureReady = DictationReducer.reduce(state, DictationEvent.CaptureReady(150L))
        assertTrue(captureReady.state.session is DictationState.Listening)
        assertEquals(
            listOf(DictationEffect.BeginAsrStream(drainBufferedAudio = true)),
            captureReady.effects,
        )
    }

    @Test
    fun duplicateTriggersDuringActiveSessionAreIgnored() {
        val activeStates = listOf(
            DictationState.Armed(TriggerSource.VOICE_ASSISTANT, 100L),
            DictationState.Listening(TriggerSource.VOICE_ASSISTANT, 100L, StreamingTranscript(), SilenceCountdown()),
            DictationState.Finalizing(StreamingTranscript(rawText = "hi"), FlushReason.USER_SEND),
            DictationState.Injecting("hi"),
            DictationState.Settling(DeliveryMode.CLIPBOARD_FALLBACK, "Copied", 500L),
        )

        for (session in activeStates) {
            val current = DictationMachineState(
                engine = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
                session = session,
            )
            val result = DictationReducer.reduce(
                current,
                DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, 999L),
            )
            assertEquals(current, result.state)
            assertTrue(result.effects.isEmpty())
        }
    }

    @Test
    fun engineFailureWhileArmedSettlesAndReturnsToIdle() {
        val armed = DictationReducer.reduce(
            DictationMachineState(engine = EngineState.Warming(cohereId)),
            DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, 1_000L),
        ).state

        val failed = DictationReducer.reduce(
            armed,
            DictationEvent.EngineFailed(cohereId, "Out of memory"),
        )
        assertEquals(EngineState.Failed(cohereId, "Out of memory"), failed.state.engine)
        val settling = failed.state.session as DictationState.Settling
        assertEquals(DeliveryMode.EMPTY_DISMISS, settling.mode)
        assertEquals("Out of memory", settling.message)
        assertEquals(
            listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS),
            ),
            failed.effects,
        )

        val dismissed = DictationReducer.reduce(failed.state, DictationEvent.SettleElapsed(settling.dismissAtMs))
        assertEquals(DictationState.Idle, dismissed.state.session)
        assertEquals(listOf(DictationEffect.HideOverlay), dismissed.effects)
    }

    @Test
    fun engineFailureWhileListeningSettlesCleanly() {
        val failed = DictationReducer.reduce(
            listeningState(),
            DictationEvent.EngineFailed(cohereId, ""),
        )
        val settling = failed.state.session as DictationState.Settling
        assertEquals("Model failed to load", settling.message)
        assertEquals(
            listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS),
            ),
            failed.effects,
        )
    }

    @Test
    fun engineEvictedWhileIdleDropsToColdAndWhileArmedRewarms() {
        val evictedIdle = DictationReducer.reduce(prewarmedState(), DictationEvent.EngineEvicted)
        assertEquals(EngineState.Cold, evictedIdle.state.engine)
        assertTrue(evictedIdle.effects.isEmpty())

        val armed = DictationMachineState(
            engine = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
            session = DictationState.Armed(TriggerSource.VOICE_ASSISTANT, 100L),
        )
        val evictedArmed = DictationReducer.reduce(armed, DictationEvent.EngineEvicted)
        assertEquals(EngineState.Cold, evictedArmed.state.engine)
        assertEquals(listOf(DictationEffect.EnsureEngineWarm), evictedArmed.effects)
    }

    @Test
    fun silentEmptySessionAutoDismissesAtSixSecondsWithoutInjecting() {
        var state = listeningState(startedAtMs = 1_000L)

        val beforeDismiss = DictationReducer.reduce(state, DictationEvent.SilenceTick(1_010L + 5_999L))
        val listening = beforeDismiss.state.session as DictationState.Listening
        assertFalse(listening.silence.armed)
        assertFalse(listening.silence.shouldShowCue)
        assertTrue(beforeDismiss.effects.isEmpty())
        state = beforeDismiss.state

        val atDismiss = DictationReducer.reduce(state, DictationEvent.SilenceTick(1_010L + 6_000L))
        assertEquals(DictationState.Idle, atDismiss.state.session)
        assertEquals(
            listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.HideOverlay,
            ),
            atDismiss.effects,
        )
    }

    @Test
    fun silenceCueAppearsAtOneSecondAndAutoSendsAtExactFiveSeconds() {
        var state = listeningState(startedAtMs = 1_000L)
        state = DictationReducer.reduce(state, DictationEvent.SpeechActivity(true, 1_200L)).state
        state = DictationReducer.reduce(state, DictationEvent.PartialTranscript("hello world", 1_500L)).state
        state = DictationReducer.reduce(state, DictationEvent.SpeechActivity(false, 2_000L)).state

        val beforeCue = DictationReducer.reduce(state, DictationEvent.SilenceTick(2_999L))
        assertFalse((beforeCue.state.session as DictationState.Listening).silence.shouldShowCue)

        val atCue = DictationReducer.reduce(beforeCue.state, DictationEvent.SilenceTick(3_000L))
        assertTrue((atCue.state.session as DictationState.Listening).silence.shouldShowCue)

        val beforeAutoSend = DictationReducer.reduce(atCue.state, DictationEvent.SilenceTick(6_999L))
        assertTrue(beforeAutoSend.state.session is DictationState.Listening)
        assertTrue(beforeAutoSend.effects.isEmpty())

        val atAutoSend = DictationReducer.reduce(beforeAutoSend.state, DictationEvent.SilenceTick(7_000L))
        val finalizing = atAutoSend.state.session as DictationState.Finalizing
        assertEquals(FlushReason.SILENCE_TIMEOUT, finalizing.reason)
        assertEquals("hello world", finalizing.transcript.rawText)
        assertEquals(
            listOf(DictationEffect.StopAudioCapture, DictationEffect.FinalizeAsrStream),
            atAutoSend.effects,
        )
    }

    @Test
    fun voiceActivityResetsSilenceCountdownAndRepeatedIdenticalPartialDoesNot() {
        var state = listeningState(startedAtMs = 1_000L)
        state = DictationReducer.reduce(state, DictationEvent.PartialTranscript("hello", 2_000L)).state

        state = DictationReducer.reduce(state, DictationEvent.SilenceTick(4_000L)).state
        assertEquals(2_000L, (state.session as DictationState.Listening).silence.elapsedSilenceMs)

        state = DictationReducer.reduce(state, DictationEvent.PartialTranscript("hello", 4_500L)).state
        state = DictationReducer.reduce(state, DictationEvent.SilenceTick(5_000L)).state
        assertEquals(3_000L, (state.session as DictationState.Listening).silence.elapsedSilenceMs)

        state = DictationReducer.reduce(state, DictationEvent.SpeechActivity(true, 5_100L)).state
        val resetSession = state.session as DictationState.Listening
        assertEquals(0L, resetSession.silence.elapsedSilenceMs)
        assertFalse(resetSession.silence.shouldShowCue)

        state = DictationReducer.reduce(state, DictationEvent.SilenceTick(9_000L)).state
        assertEquals(0L, (state.session as DictationState.Listening).silence.elapsedSilenceMs)
    }

    @Test
    fun outOfOrderSilenceTickIsClampedToZero() {
        var state = listeningState(startedAtMs = 1_000L)
        state = DictationReducer.reduce(state, DictationEvent.PartialTranscript("test", 5_000L)).state

        val jittered = DictationReducer.reduce(state, DictationEvent.SilenceTick(4_500L))
        assertEquals(0L, (jittered.state.session as DictationState.Listening).silence.elapsedSilenceMs)
    }

    @Test
    fun sendPressedHandlesEmptySilentVsSpeechVsTranscript() {
        val silent = DictationReducer.reduce(listeningState(), DictationEvent.SendPressed)
        assertEquals(DictationState.Idle, silent.state.session)
        assertEquals(
            listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.HideOverlay,
            ),
            silent.effects,
        )

        val spokeOnly = DictationReducer.reduce(
            DictationReducer.reduce(listeningState(), DictationEvent.SpeechActivity(true, 1_100L)).state,
            DictationEvent.SendPressed,
        )
        assertEquals(FlushReason.USER_SEND, (spokeOnly.state.session as DictationState.Finalizing).reason)
        assertEquals(
            listOf(DictationEffect.StopAudioCapture, DictationEffect.FinalizeAsrStream),
            spokeOnly.effects,
        )

        val withText = DictationReducer.reduce(
            DictationReducer.reduce(listeningState(), DictationEvent.PartialTranscript("ship it", 1_200L)).state,
            DictationEvent.SendPressed,
        )
        assertEquals(FlushReason.USER_SEND, (withText.state.session as DictationState.Finalizing).reason)
    }

    @Test
    fun cancelAndSystemDismissAlwaysEmitFullTeardown() {
        val states = listOf(
            DictationMachineState(session = DictationState.Armed(TriggerSource.VOICE_ASSISTANT, 100L)),
            listeningState(),
            DictationMachineState(session = DictationState.Finalizing(StreamingTranscript(rawText = "a"), FlushReason.USER_SEND)),
        )

        for (event in listOf(DictationEvent.CancelPressed, DictationEvent.SystemDismissed)) {
            for (state in states) {
                val result = DictationReducer.reduce(state, event)
                assertEquals(DictationState.Idle, result.state.session)
                assertEquals(
                    listOf(
                        DictationEffect.StopAudioCapture,
                        DictationEffect.ResetAsrStream,
                        DictationEffect.HideOverlay,
                    ),
                    result.effects,
                )
            }
        }
    }

    @Test
    fun cancelIgnoredDuringInjectingAndDismissesSettling() {
        val injecting = DictationMachineState(session = DictationState.Injecting("hello"))
        val cancelInject = DictationReducer.reduce(injecting, DictationEvent.CancelPressed)
        assertEquals(injecting, cancelInject.state)
        assertTrue(cancelInject.effects.isEmpty())

        val settling = DictationMachineState(session = DictationState.Settling(DeliveryMode.CLIPBOARD_FALLBACK, "Copied", 2_000L))
        val cancelSettle = DictationReducer.reduce(settling, DictationEvent.CancelPressed)
        assertEquals(DictationState.Idle, cancelSettle.state.session)
        assertEquals(listOf(DictationEffect.HideOverlay), cancelSettle.effects)
    }

    @Test
    fun finalizingDeliversTrimmedTextOrExitsCleanlyOnBlank() {
        val finalizing = DictationMachineState(
            session = DictationState.Finalizing(StreamingTranscript(rawText = "hello"), FlushReason.USER_SEND),
        )

        val empty = DictationReducer.reduce(finalizing, DictationEvent.FinalTranscriptReady("   "))
        assertEquals(DictationState.Idle, empty.state.session)
        assertEquals(listOf(DictationEffect.ResetAsrStream, DictationEffect.HideOverlay), empty.effects)

        val nonEmpty = DictationReducer.reduce(finalizing, DictationEvent.FinalTranscriptReady("  hello world  "))
        assertEquals(DictationState.Injecting("hello world"), nonEmpty.state.session)
        assertEquals(listOf(DictationEffect.DeliverText("hello world")), nonEmpty.effects)

        val delivered = DictationReducer.reduce(
            nonEmpty.state,
            DictationEvent.DeliveryFinished(DeliveryMode.ACCESSIBILITY_NODE, null, 3_000L),
        )
        assertEquals(
            DictationState.Settling(DeliveryMode.ACCESSIBILITY_NODE, null, 3_450L),
            delivered.state.session,
        )
        assertEquals(
            listOf(DictationEffect.ResetAsrStream, DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS)),
            delivered.effects,
        )

        val tooEarly = DictationReducer.reduce(delivered.state, DictationEvent.SettleElapsed(3_449L))
        assertTrue(tooEarly.state.session is DictationState.Settling)
        assertTrue(tooEarly.effects.isEmpty())

        val elapsed = DictationReducer.reduce(delivered.state, DictationEvent.SettleElapsed(3_450L))
        assertEquals(DictationState.Idle, elapsed.state.session)
        assertEquals(listOf(DictationEffect.HideOverlay), elapsed.effects)
    }

    @Test
    fun windowedPartialTranscriptRespectsWordBoundaries() {
        var state = listeningState(startedAtMs = 1_000L)
        state = DictationReducer.reduce(
            state,
            DictationEvent.PartialTranscript(
                text = "hello world",
                nowMs = 1_400L,
                committedPrefix = "he",
            ),
        ).state

        val transcript = (state.session as DictationState.Listening).transcript
        assertEquals("he", transcript.committedText)
        assertEquals("hello world", transcript.liveTailText)

        state = DictationReducer.reduce(
            state,
            DictationEvent.PartialTranscript(
                text = "hello world today",
                nowMs = 1_800L,
                committedPrefix = "hello world",
            ),
        ).state
        val updated = (state.session as DictationState.Listening).transcript
        assertEquals("hello world", updated.committedText)
        assertEquals("today", updated.liveTailText)
    }

    @Test
    fun customSilenceTimeoutTriggersAutoSendAtConfiguredDuration() {
        var now = 1_000L
        val machine = DictationStateMachine(
            initialState = prewarmedState(),
            clock = MonotonicClock { now },
        )
        machine.setSilenceTimeoutMs(2_000L)
        assertEquals(2_000L, machine.state.silenceTimeoutMs)

        machine.trigger(TriggerSource.VOICE_ASSISTANT)
        machine.captureReady()
        now = 1_200L
        machine.partialTranscript("custom timing")
        now = 3_199L
        machine.silenceTick()
        assertTrue(machine.state.session is DictationState.Listening)

        now = 3_200L
        val effects = machine.silenceTick()
        assertTrue(machine.state.session is DictationState.Finalizing)
        assertEquals(
            listOf(DictationEffect.StopAudioCapture, DictationEffect.FinalizeAsrStream),
            effects,
        )
    }

    @Test
    fun stateMachineUsesInjectableClockForEndToEndDictation() {
        var now = 10_000L
        val machine = DictationStateMachine(
            initialState = prewarmedState(),
            clock = MonotonicClock { now },
        )

        assertEquals(
            listOf(DictationEffect.StartAudioRingBuffer, DictationEffect.ShowOverlay),
            machine.trigger(TriggerSource.VOICE_ASSISTANT),
        )
        now += 15L
        assertEquals(
            listOf(DictationEffect.BeginAsrStream(drainBufferedAudio = true)),
            machine.captureReady(),
        )
        now += 300L
        machine.speechActivity(true)
        now += 400L
        machine.partialTranscript("open the map", committedPrefix = "open")
        now += 100L
        machine.speechActivity(false)
        now += 5_000L
        assertEquals(
            listOf(DictationEffect.StopAudioCapture, DictationEffect.FinalizeAsrStream),
            machine.silenceTick(),
        )
        assertEquals(
            listOf(DictationEffect.DeliverText("open the map.")),
            machine.dispatch(DictationEvent.FinalTranscriptReady("open the map.")),
        )
        assertEquals(
            listOf(DictationEffect.ResetAsrStream, DictationEffect.ScheduleSettleDismiss(SETTLE_DISMISS_DELAY_MS)),
            machine.deliveryFinished(DeliveryMode.ACCESSIBILITY_NODE),
        )
        now += SETTLE_DISMISS_DELAY_MS
        assertEquals(listOf(DictationEffect.HideOverlay), machine.settleElapsed())
        assertEquals(DictationState.Idle, machine.state.session)
    }

    @Test
    fun beginEditStopsCaptureSuppressesSilenceAndPartialsThenManualSendInjectsDraft() {
        var state = listeningState(startedAtMs = 1_000L)
        state = DictationReducer.reduce(state, DictationEvent.SpeechActivity(true, 1_200L)).state
        state = DictationReducer.reduce(state, DictationEvent.PartialTranscript("hello wrld", 1_500L)).state
        state = DictationReducer.reduce(state, DictationEvent.SpeechActivity(false, 2_000L)).state

        val enteredEdit = DictationReducer.reduce(state, DictationEvent.BeginEdit)
        assertEquals(DictationState.Editing("hello wrld"), enteredEdit.state.session)
        assertEquals(
            listOf(DictationEffect.StopAudioCapture, DictationEffect.ResetAsrStream),
            enteredEdit.effects,
        )
        state = enteredEdit.state

        val afterSilence = DictationReducer.reduce(state, DictationEvent.SilenceTick(12_000L))
        assertEquals(state, afterSilence.state)
        assertTrue(afterSilence.effects.isEmpty())

        val afterLatePartial = DictationReducer.reduce(state, DictationEvent.PartialTranscript("overwrite me", 12_100L))
        assertEquals(state, afterLatePartial.state)
        assertTrue(afterLatePartial.effects.isEmpty())

        val afterDraftUpdate = DictationReducer.reduce(state, DictationEvent.UpdateDraft("  hello world!  "))
        assertEquals(DictationState.Editing("  hello world!  "), afterDraftUpdate.state.session)
        assertTrue(afterDraftUpdate.effects.isEmpty())

        val uiState = OverlayUiState(session = afterDraftUpdate.state.session, engine = afterDraftUpdate.state.engine)
        assertTrue(uiState.isEditing)
        assertEquals("  hello world!  ", uiState.editableText)
        assertTrue(uiState.canSend)

        val sent = DictationReducer.reduce(afterDraftUpdate.state, DictationEvent.SendPressed)
        assertEquals(DictationState.Injecting("hello world!"), sent.state.session)
        assertEquals(listOf(DictationEffect.DeliverText("hello world!")), sent.effects)
    }

    @Test
    fun editingCancelOrBlankSendDismissesWithoutInjecting() {
        val editing = DictationMachineState(
            engine = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
            session = DictationState.Editing("temporary draft"),
        )

        val cancelled = DictationReducer.reduce(editing, DictationEvent.CancelPressed)
        assertEquals(DictationState.Idle, cancelled.state.session)
        assertEquals(
            listOf(
                DictationEffect.StopAudioCapture,
                DictationEffect.ResetAsrStream,
                DictationEffect.HideOverlay,
            ),
            cancelled.effects,
        )

        val cleared = DictationReducer.reduce(editing, DictationEvent.UpdateDraft("   "))
        assertFalse(OverlayUiState(session = cleared.state.session).canSend)
        val blankSent = DictationReducer.reduce(cleared.state, DictationEvent.SendPressed)
        assertEquals(DictationState.Idle, blankSent.state.session)
        assertEquals(
            listOf(DictationEffect.ResetAsrStream, DictationEffect.HideOverlay),
            blankSent.effects,
        )
    }

    @Test
    fun beginEditIgnoredOutsideListeningAndDuplicateTriggerIgnoredWhileEditing() {
        val idleResult = DictationReducer.reduce(prewarmedState(), DictationEvent.BeginEdit)
        assertEquals(prewarmedState(), idleResult.state)
        assertTrue(idleResult.effects.isEmpty())

        val editing = DictationMachineState(
            engine = EngineState.Prewarmed(cohereId, EngineKind.OFFLINE_COHERE),
            session = DictationState.Editing("draft"),
        )
        val triggerWhileEditing = DictationReducer.reduce(
            editing,
            DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT, 2_000L),
        )
        assertEquals(editing, triggerWhileEditing.state)
        assertTrue(triggerWhileEditing.effects.isEmpty())

        val updateOutsideEditing = DictationReducer.reduce(listeningState(), DictationEvent.UpdateDraft("nope"))
        assertTrue(updateOutsideEditing.state.session is DictationState.Listening)
        assertTrue(updateOutsideEditing.effects.isEmpty())

        val engineFailWhileEditing = DictationReducer.reduce(
            editing,
            DictationEvent.EngineFailed(cohereId, "boom"),
        )
        assertEquals(DictationState.Editing("draft"), engineFailWhileEditing.state.session)
        assertEquals(EngineState.Failed(cohereId, "boom"), engineFailWhileEditing.state.engine)
    }
}

package org.openwhisperflow.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTypesAndSilenceTest {
    @Test
    fun downloadProgressClampsFractionSafely() {
        val id = ModelId("cohere-nano-int4")
        assertEquals(0f, ModelDownloadProgress(id, 50L, 0L).fraction, 0f)
        assertEquals(0.5f, ModelDownloadProgress(id, 50L, 100L).fraction, 0.0001f)
        assertEquals(1f, ModelDownloadProgress(id, 150L, 100L).fraction, 0f)
    }

    @Test
    fun silenceCountdownComputesCueAndRemainingSeconds() {
        val unarmed = SilenceCountdown(elapsedSilenceMs = 4_000L, armed = false)
        assertFalse(unarmed.shouldShowCue)
        assertEquals(1f, unarmed.remainingFraction, 0f)
        assertEquals(5, unarmed.remainingSeconds)

        val early = SilenceCountdown(elapsedSilenceMs = 999L, armed = true)
        assertFalse(early.shouldShowCue)

        val showing = SilenceCountdown(elapsedSilenceMs = 2_000L, armed = true)
        assertTrue(showing.shouldShowCue)
        assertEquals(0.6f, showing.remainingFraction, 0.0001f)
        assertEquals(3, showing.remainingSeconds)

        val expired = SilenceCountdown(elapsedSilenceMs = 5_500L, armed = true)
        assertEquals(0f, expired.remainingFraction, 0f)
        assertEquals(0, expired.remainingSeconds)
    }

    @Test
    fun overlayUiStateProjectsTranscriptSilenceAndActions() {
        val idle = OverlayUiState()
        assertFalse(idle.isVisible)
        assertFalse(idle.canSend)

        val transcript = StreamingTranscriptDiff.diff(StreamingTranscript(), "ready now", 100L)
        val listening = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 0L,
                transcript = transcript,
                silence = SilenceCountdown(elapsedSilenceMs = 1_500L, armed = true),
            ),
        )
        assertTrue(listening.isVisible)
        assertTrue(listening.canSend)
        assertEquals("ready now", listening.transcript.rawText)
        assertTrue(listening.silence.shouldShowCue)

        val settling = OverlayUiState(
            session = DictationState.Settling(DeliveryMode.CLIPBOARD_FALLBACK, "Copied", 500L),
        )
        assertTrue(settling.isVisible)
        assertFalse(settling.canSend)
        assertEquals("Copied", settling.settlingMessage)
    }
}

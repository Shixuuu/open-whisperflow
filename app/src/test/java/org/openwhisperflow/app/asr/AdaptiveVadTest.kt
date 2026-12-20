package org.openwhisperflow.app.asr

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ

class AdaptiveVadTest {
    @Test
    fun silenceFramesStayInactiveWithNearZeroRms() {
        val vad = AdaptiveVad()
        val silent = FloatArray(320) { 0.0005f }

        var lastMeter = vad.processFrame(silent, timestampMs = 0L)
        for (frame in 1..20) {
            lastMeter = vad.processFrame(silent, timestampMs = frame * 20L)
            assertFalse(lastMeter.isSpeechActive)
        }
        assertTrue(lastMeter.rmsNormalized < 0.05f)
        assertTrue(lastMeter.peakNormalized < 0.05f)
    }

    @Test
    fun speechActivatesVadAndHoldsThroughHangoverBeforeDropping() {
        val vad = AdaptiveVad(hangoverMs = 250L, minSpeechOnsetMs = 0L)
        val speech = sineWave(length = 320, amplitude = 0.25f)
        val silence = FloatArray(320)

        val onset = vad.processFrame(speech, timestampMs = 100L)
        assertTrue(onset.isSpeechActive)
        assertTrue(onset.rmsNormalized > 0.4f)
        assertTrue(onset.peakNormalized > 0.5f)

        val duringHangover = vad.processFrame(silence, timestampMs = 200L)
        assertTrue(duringHangover.isSpeechActive)

        val stillInHangover = vad.processFrame(silence, timestampMs = 440L)
        assertTrue(stillInHangover.isSpeechActive)

        val afterHangover = vad.processFrame(silence, timestampMs = 460L)
        assertFalse(afterHangover.isSpeechActive)
    }

    @Test
    fun noiseFloorAdaptsDuringSilenceAndFreezesDuringSpeech() {
        val vad = AdaptiveVad(initialNoiseFloorDb = -52f)
        val steadyNoise = FloatArray(320) { 0.0002f }
        val loudSpeech = sineWave(length = 320, amplitude = 0.35f)

        repeat(40) { index ->
            vad.processFrame(steadyNoise, timestampMs = index * 20L)
        }
        val adaptedFloor = vad.currentNoiseFloorDb
        assertTrue("Expected noise floor to drop below -52 dB, was $adaptedFloor", adaptedFloor < -52f)

        repeat(10) { index ->
            vad.processFrame(loudSpeech, timestampMs = 1_000L + index * 20L)
        }
        assertEquals(adaptedFloor, vad.currentNoiseFloorDb, 0.0001f)
    }

    @Test
    fun singleTransientClickDoesNotActivateSpeechButSustainedSpeechDoes() {
        val vad = AdaptiveVad(minSpeechOnsetMs = 60L)
        val click = sineWave(length = 320, amplitude = 0.4f)
        val silence = FloatArray(320)

        assertFalse(vad.processFrame(click, timestampMs = 0L).isSpeechActive)
        assertFalse(vad.processFrame(silence, timestampMs = 20L).isSpeechActive)
        assertFalse(vad.processFrame(click, timestampMs = 40L).isSpeechActive)
        assertFalse(vad.processFrame(silence, timestampMs = 60L).isSpeechActive)

        assertFalse(vad.processFrame(click, timestampMs = 100L).isSpeechActive)
        assertFalse(vad.processFrame(click, timestampMs = 120L).isSpeechActive)
        assertFalse(vad.processFrame(click, timestampMs = 140L).isSpeechActive)
        assertTrue(vad.processFrame(click, timestampMs = 160L).isSpeechActive)
    }

    @Test
    fun pcm16ToFloatNormalizesFullScaleValuesIntoUnitRange() {
        val pcm = shortArrayOf(Short.MIN_VALUE, -16_384, 0, 16_384, Short.MAX_VALUE)
        val out = FloatArray(pcm.size)

        AdaptiveVad.pcm16ToFloat(pcm, pcm.size, out)

        assertEquals(-1f, out[0], 0.001f)
        assertEquals(-0.5f, out[1], 0.001f)
        assertEquals(0f, out[2], 0.001f)
        assertEquals(0.5f, out[3], 0.001f)
        assertTrue(out[4] in 0.99f..1f)
    }

    private fun sineWave(length: Int, amplitude: Float): FloatArray =
        FloatArray(length) { index ->
            amplitude * sin(2.0 * PI * 440.0 * index / AUDIO_SAMPLE_RATE_HZ).toFloat()
        }
}

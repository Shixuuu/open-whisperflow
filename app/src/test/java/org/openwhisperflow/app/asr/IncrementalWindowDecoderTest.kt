package org.openwhisperflow.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.StreamingTranscript
import org.openwhisperflow.app.core.StreamingTranscriptDiff

class IncrementalWindowDecoderTest {
    @Test
    fun emitsFirstPartialOnceMinimumAudioArrivesAndRespectsCadence() {
        var nowMs = 0L
        var decodeCalls = 0
        val outputs = ArrayDeque(listOf("hello world", "hello world how"))
        val decoder = IncrementalWindowDecoder(
            decodeWindow = {
                decodeCalls++
                outputs.removeFirstOrNull().orEmpty()
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 400L,
            minDecodeSamples = 4_000,
        )

        decoder.start()

        assertNull(decoder.acceptAudio(FloatArray(2_000)))
        assertEquals(0, decodeCalls)

        val first = decoder.acceptAudio(FloatArray(2_000))
        assertNotNull(first)
        assertEquals("", first!!.committedPrefix)
        assertEquals("hello world", first.partialTail)
        assertEquals("hello world", first.fullText)
        assertEquals(1, decodeCalls)

        nowMs = 200L
        assertNull(decoder.acceptAudio(FloatArray(3_200)))
        assertEquals(1, decodeCalls)

        nowMs = 400L
        val second = decoder.acceptAudio(FloatArray(3_200))
        assertNotNull(second)
        assertEquals("hello world", second!!.committedPrefix)
        assertEquals("how", second.partialTail)
        assertEquals("hello world how", second.fullText)
        assertEquals(2, decodeCalls)
    }

    @Test
    fun prefixStabilizationKeepsCommittedIdsStableAcrossReDecodes() {
        var nowMs = 0L
        val outputs = ArrayDeque(
            listOf(
                "turn on the lights",
                "turn on the living",
                "turn on the living room lamp",
            ),
        )
        val decoder = IncrementalWindowDecoder(
            decodeWindow = { outputs.removeFirstOrNull().orEmpty() },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 400L,
            minDecodeSamples = 1_600,
        )

        decoder.start()

        val u1 = decoder.acceptAudio(FloatArray(4_000))!!
        var transcript = StreamingTranscriptDiff.diffWindowed(
            previous = StreamingTranscript(),
            committedText = u1.committedPrefix,
            partialTail = u1.partialTail,
            nowMs = nowMs,
        )
        val initialIds = transcript.tokens.associate { it.index to it.id }

        nowMs = 400L
        val u2 = decoder.acceptAudio(FloatArray(4_000))!!
        assertEquals("turn on the", u2.committedPrefix)
        assertEquals("living", u2.partialTail)
        transcript = StreamingTranscriptDiff.diffWindowed(
            previous = transcript,
            committedText = u2.committedPrefix,
            partialTail = u2.partialTail,
            nowMs = nowMs,
        )
        val committedIdsAfterU2 = transcript.committedTokens.associate { it.index to it.id }
        assertEquals(initialIds[0], committedIdsAfterU2[0])
        assertEquals(initialIds[1], committedIdsAfterU2[1])
        assertEquals(initialIds[2], committedIdsAfterU2[2])
        assertTrue(transcript.committedTokens.all { it.isStable })

        nowMs = 800L
        val u3 = decoder.acceptAudio(FloatArray(4_000))!!
        assertEquals("turn on the living", u3.committedPrefix)
        assertEquals("room lamp", u3.partialTail)
        transcript = StreamingTranscriptDiff.diffWindowed(
            previous = transcript,
            committedText = u3.committedPrefix,
            partialTail = u3.partialTail,
            nowMs = nowMs,
        )
        assertEquals(committedIdsAfterU2[0], transcript.tokens[0].id)
        assertEquals(committedIdsAfterU2[1], transcript.tokens[1].id)
        assertEquals(committedIdsAfterU2[2], transcript.tokens[2].id)
        assertEquals(0L, transcript.tokens[0].enteredAtMs)
    }

    @Test
    fun skipsRedundantDecodesDuringSustainedSilenceAfterTrailingPass() {
        var nowMs = 0L
        var decodeCalls = 0
        val outputs = ArrayDeque(listOf("testing", "testing one two"))
        val decoder = IncrementalWindowDecoder(
            decodeWindow = {
                decodeCalls++
                outputs.removeFirstOrNull() ?: "testing one two"
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 400L,
            minDecodeSamples = 1_600,
        )

        decoder.start()
        assertNotNull(decoder.acceptAudio(FloatArray(4_000), isSpeechActive = true))
        assertEquals(1, decodeCalls)

        nowMs = 150L
        assertNull(decoder.acceptAudio(FloatArray(2_400), isSpeechActive = true))
        nowMs = 450L
        assertNotNull(decoder.acceptAudio(FloatArray(4_800), isSpeechActive = false))
        assertEquals(2, decodeCalls)

        nowMs = 900L
        assertNull(decoder.acceptAudio(FloatArray(6_400), isSpeechActive = false))
        nowMs = 1_400L
        assertNull(decoder.acceptAudio(FloatArray(6_400), isSpeechActive = false))
        assertEquals(2, decodeCalls)
    }

    @Test
    fun flushFinalDecodesFullUtteranceAndResetsForNextSession() {
        var nowMs = 0L
        val receivedLengths = mutableListOf<Int>()
        val decoder = IncrementalWindowDecoder(
            decodeWindow = { samples ->
                receivedLengths.add(samples.size)
                if (samples.size >= 8_000) "Hello, world." else "hello"
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 400L,
            minDecodeSamples = 1_600,
        )

        decoder.start()
        val partial = decoder.acceptAudio(FloatArray(4_000))
        assertEquals("hello", partial?.fullText)

        nowMs = 200L
        decoder.acceptAudio(FloatArray(4_000))
        val finalText = decoder.flushFinal()
        assertEquals("Hello, world.", finalText)
        assertEquals(listOf(4_000, 8_000), receivedLengths)
        assertEquals(0, decoder.bufferedSampleCount)

        assertNull(decoder.acceptAudio(FloatArray(1_000)))
    }

    @Test
    fun rollsSegmentAtMaxCapacityWithoutLosingPriorWords() {
        var nowMs = 0L
        val decoder = IncrementalWindowDecoder(
            decodeWindow = { samples ->
                if (samples.size >= AUDIO_SAMPLE_RATE_HZ) "first part" else "second part"
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 400L,
            minDecodeSamples = 1_000,
            maxSegmentSamples = AUDIO_SAMPLE_RATE_HZ,
        )

        decoder.start()
        decoder.acceptAudio(FloatArray(AUDIO_SAMPLE_RATE_HZ))
        assertEquals(0, decoder.bufferedSampleCount)

        nowMs = 400L
        val update = decoder.acceptAudio(FloatArray(2_000))
        assertEquals("first part", update?.committedPrefix)
        assertEquals("second part", update?.partialTail)
        assertEquals("first part second part", decoder.flushFinal())
    }

    @Test
    fun adaptsDecodeCadenceViaEwmaAndCheckpointsOnSpeechPause() {
        var nowMs = 0L
        val outputs = ArrayDeque(listOf("hello world", "hello world", "new sentence"))
        val decoder = IncrementalWindowDecoder(
            decodeWindow = {
                val next = outputs.removeFirstOrNull().orEmpty()
                nowMs += 400L
                next
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 350L,
            minDecodeSamples = 1_600,
            checkpointPauseMs = 900L,
        )

        decoder.start()
        assertNotNull(decoder.acceptAudio(FloatArray(4_000), isSpeechActive = true))
        assertTrue(decoder.ewmaDecodeMs >= 400.0)
        assertTrue(decoder.effectiveDecodeIntervalMs > 350L)

        nowMs = 1_000L
        assertNotNull(decoder.acceptAudio(FloatArray(4_000), isSpeechActive = true))
        val speechEndedAt = nowMs

        nowMs = speechEndedAt + 950L
        decoder.acceptAudio(FloatArray(1_600), isSpeechActive = false)
        assertEquals(1, decoder.checkpointCount)
        assertEquals(0, decoder.bufferedSampleCount)

        nowMs += 400L
        val next = decoder.acceptAudio(FloatArray(2_000), isSpeechActive = true)
        assertEquals("hello world", next?.committedPrefix)
        assertEquals("new sentence", next?.partialTail)
    }

    @Test
    fun quietOpeningAudioNeverTriggersDecodeOrPhantomText() {
        var nowMs = 0L
        var decodeCalls = 0
        val decoder = IncrementalWindowDecoder(
            decodeWindow = {
                decodeCalls++
                "Okay."
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 350L,
            minDecodeSamples = 3_200,
        )

        decoder.start()
        repeat(10) {
            nowMs += 300L
            assertNull(decoder.acceptAudio(FloatArray(4_800), isSpeechActive = false))
        }
        assertEquals(0, decodeCalls)
        assertEquals("", decoder.flushFinal())
        assertEquals(0, decodeCalls)
    }

    @Test
    fun prependsPreRollAudioWhenRealSpeechBeginsAfterSilence() {
        var nowMs = 0L
        val receivedSizes = mutableListOf<Int>()
        val firstDecodedSamples = mutableListOf<Float>()
        val decoder = IncrementalWindowDecoder(
            decodeWindow = { samples ->
                receivedSizes.add(samples.size)
                if (firstDecodedSamples.isEmpty()) {
                    firstDecodedSamples.addAll(samples.toList())
                }
                "hello there"
            },
            clock = MonotonicClock { nowMs },
            decodeIntervalMs = 350L,
            minDecodeSamples = 3_200,
            preRollSamples = 4_000,
        )

        decoder.start()
        // 500ms of quiet lead-in (older 4000 samples overwritten, newest 4000 kept as pre-roll)
        val oldNoise = FloatArray(4_000) { 0.01f }
        val recentPreRoll = FloatArray(4_000) { 0.05f }
        assertNull(decoder.acceptAudio(oldNoise, isSpeechActive = false))
        assertNull(decoder.acceptAudio(recentPreRoll, isSpeechActive = false))
        assertEquals(0, receivedSizes.size)

        // First real speech frame arrives (1600 samples = 100ms)
        nowMs = 500L
        val speech = FloatArray(1_600) { 0.3f }
        val update = decoder.acceptAudio(speech, isSpeechActive = true)
        assertNotNull(update)
        assertEquals("hello there", update?.fullText)
        assertEquals(listOf(5_600), receivedSizes)
        assertEquals(0.05f, firstDecodedSamples.first(), 0.0001f)
        assertEquals(0.3f, firstDecodedSamples.last(), 0.0001f)
    }
}

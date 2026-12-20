package org.openwhisperflow.app.asr

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.MonotonicClock

class AudioCaptureControllerTest {
    @Test
    fun capturesFramesIntoRingBufferAndReportsSpeechTransitions() {
        var nowMs = 0L
        val speechEvents = mutableListOf<Boolean>()
        val readyLatch = CountDownLatch(1)
        val deliveredLatch = CountDownLatch(2)
        val readIndex = AtomicInteger(0)

        val fakeSource = object : AudioRecordSource {
            override val sampleRate: Int = AUDIO_SAMPLE_RATE_HZ
            override val frameSamples: Int = 4
            private var running = false

            override fun start() {
                running = true
            }

            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                if (!running) return -1
                return when (readIndex.getAndIncrement()) {
                    0 -> {
                        buffer[offset] = 0
                        buffer[offset + 1] = 16_384
                        buffer[offset + 2] = -16_384
                        buffer[offset + 3] = 8_192
                        nowMs += 20L
                        4
                    }
                    1 -> {
                        for (i in 0 until 4) {
                            buffer[offset + i] = 12_000
                        }
                        nowMs += 20L
                        deliveredLatch.countDown()
                        4
                    }
                    else -> {
                        deliveredLatch.countDown()
                        Thread.sleep(10L)
                        0
                    }
                }
            }

            override fun stop() {
                running = false
            }

            override fun release() = Unit
        }

        val controller = AudioCaptureController(
            ringBuffer = FloatRingBuffer(capacity = 32),
            vad = AdaptiveVad(minSpeechOnsetMs = 0L),
            clock = MonotonicClock { nowMs },
            startupBlankMs = 0L,
            sourceFactory = { fakeSource },
        )

        controller.start(
            onCaptureReady = { readyLatch.countDown() },
            onSpeechActivityChanged = { active, _ -> speechEvents.add(active) },
        )

        assertTrue(readyLatch.await(2, TimeUnit.SECONDS))
        assertTrue(deliveredLatch.await(2, TimeUnit.SECONDS))
        controller.stop()

        val drained = controller.drainBufferedAudio()
        assertEquals(8, drained.size)
        assertEquals(0f, drained[0], 0.001f)
        assertEquals(0.5f, drained[1], 0.001f)
        assertEquals(-0.5f, drained[2], 0.001f)
        assertEquals(0.25f, drained[3], 0.001f)
        assertEquals(listOf(true), speechEvents)
    }

    @Test
    fun discardsInitialStartupClickBeforeForwardingAudioToBufferOrVad() {
        var nowMs = 0L
        val speechEvents = mutableListOf<Boolean>()
        val readyLatch = CountDownLatch(1)
        val deliveredLatch = CountDownLatch(1)
        val readIndex = AtomicInteger(0)

        val fakeSource = object : AudioRecordSource {
            override val sampleRate: Int = AUDIO_SAMPLE_RATE_HZ
            override val frameSamples: Int = 1_600
            private var running = false

            override fun start() {
                running = true
            }

            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                if (!running) return -1
                return when (readIndex.getAndIncrement()) {
                    0 -> {
                        // First 100ms loud mic-open transient click
                        for (i in 0 until frameSamples) {
                            buffer[offset + i] = 28_000
                        }
                        nowMs += 100L
                        frameSamples
                    }
                    1 -> {
                        // Next 100ms quiet room audio
                        for (i in 0 until frameSamples) {
                            buffer[offset + i] = 10
                        }
                        nowMs += 100L
                        deliveredLatch.countDown()
                        frameSamples
                    }
                    else -> {
                        Thread.sleep(10L)
                        0
                    }
                }
            }

            override fun stop() {
                running = false
            }

            override fun release() = Unit
        }

        val controller = AudioCaptureController(
            ringBuffer = FloatRingBuffer(capacity = 8_000),
            vad = AdaptiveVad(minSpeechOnsetMs = 0L),
            clock = MonotonicClock { nowMs },
            startupBlankMs = 100L,
            sourceFactory = { fakeSource },
        )

        controller.start(
            onCaptureReady = { readyLatch.countDown() },
            onSpeechActivityChanged = { active, _ -> speechEvents.add(active) },
        )

        assertTrue(readyLatch.await(2, TimeUnit.SECONDS))
        assertTrue(deliveredLatch.await(2, TimeUnit.SECONDS))
        controller.stop()

        val drained = controller.drainBufferedAudio()
        assertEquals(1_600, drained.size)
        assertTrue(drained.all { kotlin.math.abs(it) < 0.01f })
        assertTrue("Startup click must not trigger speech activity", speechEvents.isEmpty())
    }
}

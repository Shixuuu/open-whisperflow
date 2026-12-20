package org.openwhisperflow.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class FloatRingBufferTest {
    @Test
    fun defaultCapacityHoldsFiveSecondsAt16kHz() {
        val ring = FloatRingBuffer()
        assertEquals(80_000, ring.capacity)
        assertTrue(ring.isEmpty)
    }

    @Test
    fun preservesFifoOrderAcrossWrapAround() {
        val ring = FloatRingBuffer(capacity = 6)
        ring.write(floatArrayOf(1f, 2f, 3f, 4f))

        val firstRead = FloatArray(3)
        assertEquals(3, ring.readInto(firstRead))
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), firstRead, 0f)

        ring.write(floatArrayOf(5f, 6f, 7f, 8f))
        assertEquals(5, ring.size)
        assertArrayEquals(floatArrayOf(4f, 5f, 6f, 7f, 8f), ring.drainAll(), 0f)
        assertTrue(ring.isEmpty)
        assertEquals(0L, ring.droppedSamples)
    }

    @Test
    fun overwriteKeepsMostRecentSamplesAndTracksDroppedCount() {
        val ring = FloatRingBuffer(capacity = 5)
        ring.write(floatArrayOf(1f, 2f, 3f))
        ring.write(floatArrayOf(4f, 5f, 6f, 7f))

        assertEquals(5, ring.size)
        assertEquals(2L, ring.droppedSamples)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f, 7f), ring.drainAll(), 0f)
    }

    @Test
    fun singleWriteLargerThanCapacityRetainsTail() {
        val ring = FloatRingBuffer(capacity = 4)
        ring.write(floatArrayOf(10f, 11f))
        ring.write(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))

        assertEquals(4, ring.size)
        assertEquals(4L, ring.droppedSamples)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f), ring.drainAll(), 0f)
    }

    @Test
    fun supportsSlicedWriteAndReadIntoWithOffsets() {
        val ring = FloatRingBuffer(capacity = 5)
        ring.write(floatArrayOf(99f, 1f, 2f, 3f, 88f), offset = 1, length = 3)
        val dest = FloatArray(5) { -1f }
        val read = ring.readInto(dest, offset = 2, maxLength = 2)

        assertEquals(2, read)
        assertArrayEquals(floatArrayOf(-1f, -1f, 1f, 2f, -1f), dest, 0f)
        assertArrayEquals(floatArrayOf(3f), ring.drainAll(), 0f)
    }

    @Test
    fun clearResetsSizeAndDroppedCount() {
        val ring = FloatRingBuffer(capacity = 3)
        ring.write(floatArrayOf(1f, 2f, 3f, 4f, 5f))
        assertEquals(2L, ring.droppedSamples)

        ring.clear()
        assertEquals(0, ring.size)
        assertTrue(ring.isEmpty)
        assertEquals(0L, ring.droppedSamples)
        assertArrayEquals(FloatArray(0), ring.drainAll(), 0f)
    }

    @Test
    fun concurrentProducerAndConsumerNeverCorruptSequence() {
        val ring = FloatRingBuffer(capacity = 4_096)
        val totalSamples = 20_000
        val error = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(2)

        thread {
            try {
                var value = 0
                val chunk = FloatArray(64)
                while (value < totalSamples) {
                    val count = minOf(chunk.size, totalSamples - value)
                    for (i in 0 until count) {
                        chunk[i] = (value + i).toFloat()
                    }
                    ring.write(chunk, 0, count)
                    value += count
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }

        val received = ArrayList<Float>(totalSamples)
        thread {
            try {
                val scratch = FloatArray(128)
                var idleReads = 0
                while (idleReads < 200) {
                    val read = ring.readInto(scratch)
                    if (read > 0) {
                        idleReads = 0
                        for (i in 0 until read) {
                            received.add(scratch[i])
                        }
                    } else {
                        idleReads++
                        Thread.yield()
                    }
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }

        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(null, error.get())
        assertTrue(received.isNotEmpty())
        for (i in 1 until received.size) {
            assertTrue("Expected strictly increasing sequence at $i", received[i] > received[i - 1])
        }
        assertEquals(totalSamples.toLong(), received.size.toLong() + ring.size.toLong() + ring.droppedSamples)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveCapacity() {
        FloatRingBuffer(capacity = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOutOfBoundsWriteSlice() {
        FloatRingBuffer(capacity = 4).write(FloatArray(2), offset = 1, length = 2)
    }
}

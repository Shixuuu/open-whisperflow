package org.openwhisperflow.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTranscriptDiffTest {
    @Test
    fun incrementalGrowthPreservesPrefixIdsAndTimestamps() {
        val first = StreamingTranscriptDiff.diff(StreamingTranscript(), "I am heading", 100L)
        assertEquals(3, first.tokens.size)
        assertTrue(first.tokens.all { !it.isStable && it.enteredAtMs == 100L })

        val second = StreamingTranscriptDiff.diff(first, "I am heading home", 350L)
        assertEquals(4, second.tokens.size)
        for (i in 0..2) {
            assertEquals(first.tokens[i].id, second.tokens[i].id)
            assertEquals(100L, second.tokens[i].enteredAtMs)
            assertTrue(second.tokens[i].isStable)
        }
        assertFalse(second.tokens[3].isStable)
        assertEquals(350L, second.tokens[3].enteredAtMs)
        assertTrue(second.tokens[3].id > first.tokens.last().id)
        assertEquals("I am heading", second.committedText)
        assertEquals("home", second.liveTailText)
    }

    @Test
    fun tailCorrectionReplacesOnlyChangedSuffixWithFreshIds() {
        val first = StreamingTranscriptDiff.diff(StreamingTranscript(), "meet me at noon", 100L)
        val second = StreamingTranscriptDiff.diff(first, "meet me at nine pm", 400L)

        for (i in 0..2) {
            assertEquals(first.tokens[i].id, second.tokens[i].id)
            assertEquals(100L, second.tokens[i].enteredAtMs)
            assertTrue(second.tokens[i].isStable)
        }
        assertNotEquals(first.tokens[3].id, second.tokens[3].id)
        assertEquals(400L, second.tokens[3].enteredAtMs)
        assertEquals(400L, second.tokens[4].enteredAtMs)
        assertFalse(second.tokens[3].isStable)
        assertFalse(second.tokens[4].isStable)
    }

    @Test
    fun identicalUpdateStabilizesWithoutChangingIdsOrTimestamps() {
        val first = StreamingTranscriptDiff.diff(StreamingTranscript(), "hello world", 100L)
        val second = StreamingTranscriptDiff.diff(first, "hello   world", 500L)

        assertEquals("hello world", second.rawText)
        assertEquals(first.tokens.map { it.id }, second.tokens.map { it.id })
        assertEquals(first.tokens.map { it.enteredAtMs }, second.tokens.map { it.enteredAtMs })
        assertTrue(second.tokens.all { it.isStable })
    }

    @Test
    fun blankInputClearsTokensWhileKeepingNextTokenIdMonotonic() {
        val first = StreamingTranscriptDiff.diff(StreamingTranscript(), "alpha beta", 100L)
        val cleared = StreamingTranscriptDiff.diff(first, "   ", 200L)

        assertTrue(cleared.isEmpty)
        assertTrue(cleared.tokens.isEmpty())
        assertEquals(first.nextTokenId, cleared.nextTokenId)

        val resumed = StreamingTranscriptDiff.diff(cleared, "gamma", 300L)
        assertTrue(resumed.tokens.single().id >= first.nextTokenId)
    }

    @Test
    fun diffWindowedSeparatesCommittedAndLiveTailWithoutFlicker() {
        val pass1 = StreamingTranscriptDiff.diffWindowed(
            previous = StreamingTranscript(),
            committedText = "",
            partialTail = "the quick brown",
            nowMs = 100L,
        )
        assertEquals("", pass1.committedText)
        assertEquals("the quick brown", pass1.liveTailText)

        val pass2 = StreamingTranscriptDiff.diffWindowed(
            previous = pass1,
            committedText = "the quick",
            partialTail = "brown fox",
            nowMs = 450L,
        )
        assertEquals("the quick", pass2.committedText)
        assertEquals("brown fox", pass2.liveTailText)
        assertEquals(pass1.tokens[0].id, pass2.tokens[0].id)
        assertEquals(pass1.tokens[1].id, pass2.tokens[1].id)
        assertEquals(pass1.tokens[2].id, pass2.tokens[2].id)
        assertEquals(100L, pass2.tokens[0].enteredAtMs)
        assertEquals(100L, pass2.tokens[1].enteredAtMs)
        assertEquals(100L, pass2.tokens[2].enteredAtMs)
        assertTrue(pass2.tokens[0].isStable)
        assertTrue(pass2.tokens[1].isStable)
        assertFalse(pass2.tokens[2].isStable)
        assertFalse(pass2.tokens[3].isStable)
        assertEquals(450L, pass2.tokens[3].enteredAtMs)
    }
}

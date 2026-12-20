package org.openwhisperflow.app.autocorrect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencePieceUnigramTokenizerTest {

    private fun buildTokenizerJson(): String = """
        {
          "version": "1.0",
          "model": {
            "type": "Unigram",
            "unk_id": 2,
            "vocab": [
              ["<pad>", 0.0],
              ["</s>", 0.0],
              ["<unk>", 0.0],
              ["\u2581", -2.0],
              ["\u2581the", -1.5],
              ["\u2581quick", -1.8],
              ["\u2581brown", -1.9],
              ["\u2581fox", -2.1],
              ["\u2581go", -2.2],
              ["es", -2.5],
              ["\u2581goes", -1.6],
              ["t", -4.0],
              ["h", -4.0],
              ["e", -4.0],
              ["g", -4.0],
              ["o", -4.0],
              ["s", -4.0],
              [".", -3.0],
              ["<extra_id_0>", 0.0]
            ]
          },
          "added_tokens": [
            {"id": 0, "content": "<pad>", "special": true},
            {"id": 1, "content": "</s>", "special": true},
            {"id": 2, "content": "<unk>", "special": true},
            {"id": 18, "content": "<extra_id_0>", "special": true}
          ],
          "pre_tokenizer": {
            "type": "Metaspace",
            "replacement": "\u2581",
            "add_prefix_space": true
          }
        }
    """.trimIndent()

    @Test
    fun viterbiPrefersHigherScoringWholePiece() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        val ids = tok.encode("the goes.", addEos = true)
        assertArrayEquals(longArrayOf(4L, 10L, 17L, 1L), ids)
    }

    @Test
    fun encodeDecodeRoundTripAndWhitespaceCollapse() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        val ids = tok.encode("the   quick  brown fox.", addEos = true)
        assertEquals(1L, ids.last())
        assertEquals("the quick brown fox.", tok.decode(ids, skipSpecialTokens = true))
        assertEquals("the quick brown fox.</s>", tok.decode(ids, skipSpecialTokens = false))
    }

    @Test
    fun encodesWithoutEosWhenRequested() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        val ids = tok.encode("the fox", addEos = false)
        assertArrayEquals(longArrayOf(4L, 7L), ids)
        assertEquals("the fox", tok.decode(ids))
    }

    @Test
    fun preservesAddedSpecialTokensAndMergesUnknowns() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        val withSpacedSpecial = tok.encode("the<extra_id_0> fox", addEos = true)
        assertArrayEquals(longArrayOf(4L, 18L, 7L, 1L), withSpacedSpecial)
        assertEquals("the fox", tok.decode(withSpacedSpecial, skipSpecialTokens = true))

        val withAdjacentSpecial = tok.encode("the<extra_id_0>go", addEos = true)
        assertArrayEquals(longArrayOf(4L, 18L, 14L, 15L, 1L), withAdjacentSpecial)
        assertEquals("thego", tok.decode(withAdjacentSpecial, skipSpecialTokens = true))

        val withUnk = tok.encode("the xyz fox", addEos = false)
        assertArrayEquals(longArrayOf(4L, 3L, 2L, 7L), withUnk)
    }

    @Test
    fun handlesSupplementaryUnicodeWithoutSplittingSurrogates() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        val ids = tok.encode("the \uD83D\uDE00\uD83D\uDE01 fox", addEos = false)
        assertTrue(ids.contains(2L))
        assertArrayEquals(longArrayOf(4L, 3L, 2L, 7L), ids)
    }

    @Test
    fun emptyInputHandling() {
        val tok = SentencePieceUnigramTokenizer.fromJson(buildTokenizerJson())
        assertArrayEquals(longArrayOf(1L), tok.encode("", addEos = true))
        assertArrayEquals(longArrayOf(), tok.encode("", addEos = false))
        assertEquals("", tok.decode(longArrayOf()))
    }
}

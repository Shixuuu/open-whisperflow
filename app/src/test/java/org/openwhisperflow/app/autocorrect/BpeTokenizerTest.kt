package org.openwhisperflow.app.autocorrect

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BpeTokenizerTest {

    private fun buildSampleBpeJson(): String = """
        {
          "version": "1.0",
          "added_tokens": [
            {"id": 0, "content": "<|pad|>", "special": true},
            {"id": 1, "content": "<|startoftext|>", "special": true},
            {"id": 2, "content": "<|endoftext|>", "special": true},
            {"id": 6, "content": "<|im_start|>", "special": true},
            {"id": 7, "content": "<|im_end|>", "special": true}
          ],
          "pre_tokenizer": {
            "type": "Sequence",
            "pretokenizers": [
              {
                "type": "Split",
                "pattern": {
                  "Regex": "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}{1,3}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"
                },
                "behavior": "Isolated",
                "invert": false
              },
              {
                "type": "ByteLevel",
                "add_prefix_space": false,
                "trim_offsets": true,
                "use_regex": false
              }
            ]
          },
          "model": {
            "type": "BPE",
            "vocab": {
              "<|pad|>": 0,
              "<|startoftext|>": 1,
              "<|endoftext|>": 2,
              "<|im_start|>": 6,
              "<|im_end|>": 7,
              "h": 8,
              "e": 9,
              "l": 10,
              "o": 11,
              "he": 12,
              "ll": 13,
              "hello": 14,
              "Ġ": 15,
              "w": 16,
              "r": 17,
              "d": 18,
              "Ġw": 19,
              "or": 20,
              "ld": 21,
              "Ġworld": 22,
              "Ċ": 23,
              ".": 24,
              "!": 25,
              "é": 26,
              "Ã": 27,
              "©": 28,
              "u": 29,
              "s": 30,
              "er": 31,
              "user": 32
            },
            "merges": [
              ["h", "e"],
              ["l", "l"],
              ["he", "ll"],
              ["hell", "o"],
              ["o", "r"],
              ["l", "d"],
              ["Ġ", "w"],
              ["Ġw", "or"],
              ["Ġwor", "ld"],
              ["e", "r"],
              ["u", "s"],
              ["us", "er"]
            ]
          }
        }
    """.trimIndent()

    @Test
    fun encodesSpecialChatTokensVerbatimAndRoundTrips() {
        val tok = BpeTokenizer.fromJson(buildSampleBpeJson())
        val text = "<|startoftext|><|im_start|>user\nhello world!<|im_end|>\n"
        val ids = tok.encode(text, addEos = false)
        assertEquals(1L, ids[0])
        assertEquals(6L, ids[1])
        assertEquals(7L, ids[ids.size - 2])
        assertEquals(23L, ids[ids.size - 1])
        assertEquals("user\nhello world!\n", tok.decode(ids, skipSpecialTokens = true))
        assertEquals(text, tok.decode(ids, skipSpecialTokens = false))
    }

    @Test
    fun appliesBpeMergesInPriorityOrder() {
        val tok = BpeTokenizer.fromJson(buildSampleBpeJson())
        // "hello" splits to h, e, l, l, o -> merges he, ll (no hell in vocab so stops at he, ll, o)
        val ids = tok.encode("he", addEos = false)
        assertArrayEquals(longArrayOf(12L), ids)
        val worldIds = tok.encode(" world", addEos = false)
        // Merges in priority order: (o,r)->or, (l,d)->ld, (Ġ,w)->Ġw, (Ġw,or)->Ġwor, (Ġwor,ld)->Ġworld (22)
        assertArrayEquals(longArrayOf(22L), worldIds)
        assertEquals(" world", tok.decode(worldIds, skipSpecialTokens = true))
    }

    @Test
    fun handlesUtf8MultibyteByteLevelRoundTrip() {
        val tok = BpeTokenizer.fromJson(buildSampleBpeJson())
        val ids = tok.encode("é", addEos = false)
        // UTF-8 bytes of 'é' are 0xC3 (Ã) 0xA9 (©)
        assertArrayEquals(longArrayOf(27L, 28L), ids)
        assertEquals("é", tok.decode(ids, skipSpecialTokens = true))
    }

    @Test
    fun emptyInputAndStringMergesFormat() {
        val json = """
            {
              "model": {
                "type": "BPE",
                "vocab": {"<|pad|>": 0, "<|im_end|>": 7, "a": 8, "b": 9, "ab": 10},
                "merges": ["a b"]
              }
            }
        """.trimIndent()
        val tok = BpeTokenizer.fromJson(json)
        assertArrayEquals(longArrayOf(), tok.encode("", addEos = false))
        assertArrayEquals(longArrayOf(7L), tok.encode("", addEos = true))
        assertArrayEquals(longArrayOf(10L), tok.encode("ab", addEos = false))
        assertEquals("ab", tok.decode(longArrayOf(10L)))
    }

    @Test
    fun roundTripsRealLfm25TokenizerWhenPresent() {
        val localTokenizer = File(
            "/home/shixu/.gemini/antigravity/brain/f8765969-6492-4524-b461-2639a31b157a/scratch/lfm_inspect/tokenizer.json",
        )
        if (!localTokenizer.isFile) return
        val tok = BpeTokenizer.fromFile(localTokenizer)
        assertEquals(7, tok.eosId)
        assertEquals(1, tok.bosId)
        assertEquals(0, tok.padId)
        assertTrue(tok.vocabSize >= 64400)

        val prompt = AutocorrectModelCatalog.LFM25_350M_Q4F16.formatPrompt(
            "i went to the store to buy to apples and their really good",
        )
        val ids = tok.encode(prompt, addEos = false)
        assertEquals(1L, ids.first())
        assertEquals(prompt, tok.decode(ids, skipSpecialTokens = false))

        val sample = "He doesn’t know where he put his keys — café 123!"
        assertEquals(sample, tok.decode(tok.encode(sample, addEos = false), skipSpecialTokens = true))
    }
}

package org.openwhisperflow.app.autocorrect

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContextualAutocorrectEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class PhraseTokenizer(
        phrases: List<String>,
    ) {
        val vocab: List<String> = listOf("<pad>", "</s>", "<unk>", "\u2581") +
            phrases.map { it.replace(' ', '\u2581') }
        val tokenizer = SentencePieceUnigramTokenizer(
            pieces = vocab,
            scores = DoubleArray(vocab.size) { i -> if (i <= 3) -5.0 else -0.1 },
            unkId = 2,
            eosId = 1,
            padId = 0,
            specialTokenIds = setOf(0, 1, 2),
            addedTokens = emptyMap(),
            metaspace = '\u2581',
            addPrefixSpace = true,
        )

        fun idsFor(text: String): LongArray = tokenizer.encode(text, addEos = false)
    }

    private class FakeRunner(
        private val handler: (inputIds: LongArray) -> LongArray?,
        private val onCancel: () -> Unit = {},
    ) : Seq2SeqModelRunner {
        val calls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)
        val released = AtomicBoolean(false)

        override fun generate(
            inputIds: LongArray,
            decoderStartTokenId: Long,
            eosTokenId: Long,
            maxNewTokens: Int,
        ): LongArray? {
            calls.incrementAndGet()
            return handler(inputIds)
        }

        override fun cancel() {
            cancelCalls.incrementAndGet()
            onCancel()
        }

        override fun release() {
            released.set(true)
        }
    }

    @Test
    fun catalogDefaultsToLfm25AndContainsVerifiedChecksums() {
        val lfm = AutocorrectModelCatalog.DEFAULT
        assertEquals(AutocorrectModelCatalog.LFM25_350M_ID, lfm.id.value)
        assertEquals(AutocorrectArchitecture.CAUSAL_LM, lfm.architecture)
        assertEquals("onnx-community/LFM2.5-350M-ONNX", lfm.repoId)
        assertEquals(258_451_784L, lfm.totalSizeBytes)
        assertEquals(6, lfm.modelSpec.files.size)
        assertTrue(lfm.modelSpec.files.all { it.sha256?.length == 64 })
        assertTrue(lfm.modelSpec.recommended)
        assertTrue(lfm.promptPrefix.contains("<|im_start|>system"))
        assertTrue(lfm.promptSuffix.contains("<|im_start|>assistant"))
        assertEquals(4, lfm.recommendedThreads)
        assertEquals(7L, lfm.eosTokenId)

        val coedit = AutocorrectModelCatalog.COEDIT_SMALL
        assertEquals(AutocorrectArchitecture.SEQ2SEQ_T5, coedit.architecture)
        assertEquals("vikasghodke/quietchip-grammar-coedit-small-onnx", coedit.repoId)
        assertEquals(97_078_124L, coedit.totalSizeBytes)
        assertEquals(5, coedit.modelSpec.files.size)
        assertTrue(coedit.modelSpec.files.all { it.sha256?.length == 64 })
        assertFalse(coedit.modelSpec.recommended)

        val tiny = AutocorrectModelCatalog.T5_TINY_GEC
        assertEquals(AutocorrectArchitecture.SEQ2SEQ_T5, tiny.architecture)
        assertEquals("rabden/t5-tiny-gec-hone", tiny.repoId)
        assertEquals(34_838_884L, tiny.totalSizeBytes)
        assertEquals(5, tiny.modelSpec.files.size)
        assertTrue(tiny.modelSpec.files.all { it.sha256?.length == 64 })
    }

    @Test
    fun passesThroughRawTextWhenNotReady() = runBlocking {
        val engine = ContextualAutocorrectEngine()
        assertFalse(engine.isReady.value)
        assertEquals("she go home", engine.correct("she go home"))
        assertEquals("she go home.", engine.correctStreaming("she go home."))
    }

    @Test
    fun clauseSplitterPreservesWhitespaceAndTermination() {
        val parts = ClauseSplitter.split("  He go home.  She eat now")
        assertEquals(2, parts.size)
        assertEquals("  ", parts[0].leadingWhitespace)
        assertEquals("He go home.", parts[0].body)
        assertEquals("  ", parts[0].trailingWhitespace)
        assertTrue(parts[0].isTerminated)
        assertEquals("", parts[1].leadingWhitespace)
        assertEquals("She eat now", parts[1].body)
        assertFalse(parts[1].isTerminated)
    }

    @Test
    fun editGuardSanitizesQuotesAndChatterAndRejectsHallucinations() {
        assertEquals(
            "I think it will be a great day.",
            EditGuard.sanitizeCandidate("I think its going to be a great day", "\"I think it will be a great day.\""),
        )
        assertEquals(
            "He doesn't know.",
            EditGuard.sanitizeCandidate("he dont know", "He doesn't know.<|im_end|>\nExtra commentary"),
        )
        assertTrue(EditGuard.shouldAccept("She go to the store.", "She goes to the store."))
        assertTrue(EditGuard.shouldAccept("their going home.", "They're going home."))
        assertFalse(EditGuard.shouldAccept("She go home.", ""))
        assertFalse(
            EditGuard.shouldAccept(
                "She go home.",
                "I cannot help with that grammatical request today at all.",
            ),
        )
        assertFalse(EditGuard.shouldAccept("I saw two cats.", "We ran far away."))
        assertFalse(
            EditGuard.shouldAccept(
                "hi ok",
                "hi one two three four five ok",
            ),
        )
    }

    @Test
    fun streamingOnlyCorrectsCommittedClausesAndCachesThem() = runBlocking {
        val raw1 = "She go home."
        val fix1 = "She goes home."
        val raw2 = "he eat lunch"
        val fix2 = "He ate lunch"
        val pt = PhraseTokenizer(
            listOf(
                "\u2581Fix\u2581grammatical\u2581errors\u2581in\u2581this\u2581sentence:\u2581",
                raw1,
                fix1,
                raw2,
                fix2,
            ),
        )
        val runner = FakeRunner(
            handler = { inputIds ->
                val text = pt.tokenizer.decode(inputIds)
                when {
                    text.endsWith(raw1) -> pt.idsFor(fix1)
                    text.endsWith(raw2) -> pt.idsFor(fix2)
                    else -> null
                }
            },
        )
        val engine = ContextualAutocorrectEngine(activeSpec = AutocorrectModelCatalog.COEDIT_SMALL)
        engine.attachForTesting(pt.tokenizer, runner)

        val live1 = engine.correctStreaming("She go home. he eat")
        assertEquals("She goes home. he eat", live1)
        assertEquals(1, runner.calls.get())

        val live2 = engine.correctStreaming("She go home. he eat lunch")
        assertEquals("She goes home. he eat lunch", live2)
        assertEquals(1, runner.calls.get())
        assertEquals(1L, engine.telemetry.value.cacheHits)

        val finalText = engine.correct("She go home. he eat lunch")
        assertEquals("She goes home. He ate lunch", finalText)
        assertEquals(2, runner.calls.get())
        assertEquals(2L, engine.telemetry.value.cacheHits)
        assertEquals(2L, engine.telemetry.value.cacheMisses)
    }

    @Test
    fun hallucinatedOutputIsRejectedAndCachedAsRaw() = runBlocking {
        val raw = "I go home."
        val bad = "Totally unrelated hallucinated response that should be discarded."
        val pt = PhraseTokenizer(listOf(raw, bad))
        val runner = FakeRunner(handler = { pt.idsFor(bad) })
        val engine = ContextualAutocorrectEngine(activeSpec = AutocorrectModelCatalog.COEDIT_SMALL)
        engine.attachForTesting(pt.tokenizer, runner)

        assertEquals(raw, engine.correct(raw))
        assertEquals(1, runner.calls.get())
        assertEquals(1L, engine.telemetry.value.rejectedEdits)

        assertEquals(raw, engine.correct(raw))
        assertEquals(1, runner.calls.get())
    }

    @Test
    fun timeoutCancelsRunnerAndFallsBackWithoutCaching() = runBlocking {
        val raw = "Wait for timeout."
        val pt = PhraseTokenizer(listOf(raw))
        val cancelled = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val runner = FakeRunner(
            handler = {
                if (calls.incrementAndGet() == 1) {
                    cancelled.await(2, TimeUnit.SECONDS)
                    null
                } else {
                    pt.idsFor(raw)
                }
            },
            onCancel = { cancelled.countDown() },
        )
        val engine = ContextualAutocorrectEngine(
            activeSpec = AutocorrectModelCatalog.COEDIT_SMALL,
            liveTimeoutMs = 40L,
            finalTimeoutMs = 40L,
        )
        engine.attachForTesting(pt.tokenizer, runner)

        val first = engine.correctStreaming(raw)
        assertEquals(raw, first)
        assertTrue(runner.cancelCalls.get() >= 1)
        assertEquals(1L, engine.telemetry.value.timeouts)

        val second = engine.correctWithTimeout(raw, timeoutMs = 500L)
        assertEquals(raw, second)
        assertEquals(2, calls.get())
    }

    @Test
    fun loadFromDirectoryChecksCausalExternalDataAndBpeTokenizer() {
        val dir = tempFolder.newFolder("lfm25")
        val spec = AutocorrectModelCatalog.LFM25_350M_Q4F16
        val engine = ContextualAutocorrectEngine(
            activeSpec = spec,
            runnerFactory = { _, _, _ -> FakeRunner(handler = { longArrayOf() }) },
        )
        assertFalse(engine.isModelInstalled(dir))
        assertFalse(engine.loadFromDirectory(dir))

        File(dir, spec.decoderRelativePath).apply {
            parentFile?.mkdirs()
            writeText("onnx-graph")
        }
        File(dir, spec.tokenizerRelativePath).writeText(
            """
            {
              "added_tokens": [
                {"id": 0, "content": "<|pad|>", "special": true},
                {"id": 1, "content": "<|startoftext|>", "special": true},
                {"id": 7, "content": "<|im_end|>", "special": true}
              ],
              "model": {
                "type": "BPE",
                "vocab": {"<|pad|>": 0, "<|startoftext|>": 1, "<|im_end|>": 7, "a": 8},
                "merges": []
              }
            }
            """.trimIndent(),
        )
        // Missing external .onnx_data must still be treated as NOT installed
        assertFalse(engine.isModelInstalled(dir))

        File(dir, spec.externalDataRelativePath!!).apply {
            parentFile?.mkdirs()
            writeText("onnx-weights")
        }
        assertTrue(engine.isModelInstalled(dir))
        assertTrue(engine.loadFromDirectory(dir))
        assertTrue(engine.isReady.value)
        engine.release()
        assertFalse(engine.isReady.value)
    }

    @Test
    fun loadFromDirectorySupportsLegacyT5Seq2Seq() {
        val dir = tempFolder.newFolder("coedit")
        val spec = AutocorrectModelCatalog.COEDIT_SMALL
        val engine = ContextualAutocorrectEngine(
            activeSpec = spec,
            runnerFactory = { _, _, _ -> FakeRunner(handler = { longArrayOf() }) },
        )
        assertFalse(engine.isModelInstalled(dir))

        File(dir, spec.encoderRelativePath).apply {
            parentFile?.mkdirs()
            writeText("enc")
        }
        File(dir, spec.decoderRelativePath).apply {
            parentFile?.mkdirs()
            writeText("dec")
        }
        File(dir, spec.tokenizerRelativePath).writeText(
            """
            {
              "model": {
                "type": "Unigram",
                "unk_id": 2,
                "vocab": [["<pad>", 0.0], ["</s>", 0.0], ["<unk>", 0.0], ["\u2581", -1.0]]
              }
            }
            """.trimIndent(),
        )
        assertTrue(engine.isModelInstalled(dir))
        assertTrue(engine.loadFromDirectory(dir, numThreads = 2))
        assertTrue(engine.isReady.value)
        engine.release()
        assertFalse(engine.isReady.value)
    }

    @Test
    fun lruCacheEvictsOldestEntries() = runBlocking {
        val pt = PhraseTokenizer(listOf("a.", "b.", "c."))
        val runner = FakeRunner(handler = { it })
        val engine = ContextualAutocorrectEngine(
            activeSpec = AutocorrectModelCatalog.COEDIT_SMALL,
            maxCacheEntries = 2,
        )
        engine.attachForTesting(pt.tokenizer, runner)

        engine.correct("a.")
        engine.correct("b.")
        engine.correct("c.")
        assertEquals(3, runner.calls.get())

        engine.correct("b.")
        assertEquals(3, runner.calls.get())

        engine.correct("a.")
        assertEquals(4, runner.calls.get())
    }
}

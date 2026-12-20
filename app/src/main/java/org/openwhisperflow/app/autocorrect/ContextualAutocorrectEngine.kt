package org.openwhisperflow.app.autocorrect

import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.openwhisperflow.app.asr.SocRuntimeOptimizer
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.Quantization
import org.openwhisperflow.app.core.TranscriptAutocorrector

data class AutocorrectTelemetry(
    val lastLatencyMs: Long = 0L,
    val cacheHits: Long = 0L,
    val cacheMisses: Long = 0L,
    val timeouts: Long = 0L,
    val rejectedEdits: Long = 0L,
)

data class ClauseSegment(
    val leadingWhitespace: String,
    val body: String,
    val trailingWhitespace: String,
    val isTerminated: Boolean,
)

object ClauseSplitter {
    fun split(text: String): List<ClauseSegment> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<ClauseSegment>()
        var index = 0
        val length = text.length

        while (index < length) {
            val leadStart = index
            while (index < length && text[index].isWhitespace()) {
                index++
            }
            val leading = text.substring(leadStart, index)
            if (index >= length) {
                result.add(
                    ClauseSegment(
                        leadingWhitespace = leading,
                        body = "",
                        trailingWhitespace = "",
                        isTerminated = false,
                    ),
                )
                break
            }

            val bodyStart = index
            var terminated = false
            while (index < length) {
                val c = text[index]
                if (c == '.' || c == '?' || c == '!' || c == ';' || c == '\n') {
                    while (index < length && (text[index] == '.' || text[index] == '?' || text[index] == '!' || text[index] == ';')) {
                        index++
                    }
                    terminated = true
                    break
                }
                index++
            }
            val body = text.substring(bodyStart, index)

            val trailStart = index
            while (index < length && (text[index] == ' ' || text[index] == '\t' || text[index] == '\r' || text[index] == '\n')) {
                index++
            }
            val trailing = text.substring(trailStart, index)

            result.add(
                ClauseSegment(
                    leadingWhitespace = leading,
                    body = body,
                    trailingWhitespace = trailing,
                    isTerminated = terminated,
                ),
            )
        }
        return result
    }
}

object EditGuard {
    const val MAX_LENGTH_CHANGE_RATIO: Double = 0.35
    const val MAX_SHORT_CLAUSE_WORD_DELTA: Int = 4
    const val SHORT_CLAUSE_MAX_WORDS: Int = 10
    const val MAX_NORMALIZED_EDIT_RATIO: Double = 0.45

    fun shouldAccept(raw: String, candidate: String): Boolean {
        val rawTrimmed = raw.trim()
        val candTrimmed = candidate.trim()
        if (rawTrimmed.isEmpty()) return false
        if (candTrimmed.isEmpty()) return false
        if (rawTrimmed == candTrimmed) return true

        val lengthDelta = abs(candTrimmed.length - rawTrimmed.length).toDouble() / rawTrimmed.length.toDouble()
        if (lengthDelta > MAX_LENGTH_CHANGE_RATIO) return false

        val rawWords = rawTrimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        val candWords = candTrimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (rawWords.size <= SHORT_CLAUSE_MAX_WORDS &&
            abs(candWords.size - rawWords.size) > MAX_SHORT_CLAUSE_WORD_DELTA
        ) {
            return false
        }

        val editRatio = normalizedLevenshtein(rawTrimmed.lowercase(), candTrimmed.lowercase())
        return editRatio <= MAX_NORMALIZED_EDIT_RATIO
    }

    fun normalizedLevenshtein(a: String, b: String): Double {
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 0.0
        return levenshtein(a, b).toDouble() / maxLen.toDouble()
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(prev[j] + 1, curr[j - 1] + 1),
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}

@OptIn(ExperimentalCoroutinesApi::class)
class ContextualAutocorrectEngine(
    val activeSpec: AutocorrectModelSpec = AutocorrectModelCatalog.DEFAULT,
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val liveTimeoutMs: Long = DEFAULT_LIVE_TIMEOUT_MS,
    private val finalTimeoutMs: Long = DEFAULT_FINAL_TIMEOUT_MS,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val runnerFactory: (encoderFile: File, decoderFile: File, numThreads: Int) -> Seq2SeqModelRunner = { enc, dec, threads ->
        OrtT5Runner.load(enc, dec, threads)
    },
) : TranscriptAutocorrector {

    private data class LoadedBackend(
        val tokenizer: SentencePieceUnigramTokenizer,
        val runner: Seq2SeqModelRunner,
    )

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _telemetry = MutableStateFlow(AutocorrectTelemetry())
    val telemetry: StateFlow<AutocorrectTelemetry> = _telemetry.asStateFlow()

    private val backendRef = AtomicReference<LoadedBackend?>(null)
    private val activeJobRef = AtomicReference<Job?>(null)

    private val cacheLock = Any()
    private val clauseCache = object : LinkedHashMap<String, String>(maxCacheEntries.coerceAtLeast(16), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxCacheEntries.coerceAtLeast(1)
    }

    fun isModelInstalled(modelDir: File): Boolean =
        File(modelDir, activeSpec.encoderRelativePath).isFile &&
            File(modelDir, activeSpec.decoderRelativePath).isFile &&
            File(modelDir, activeSpec.tokenizerRelativePath).isFile

    fun attachForTesting(tokenizer: SentencePieceUnigramTokenizer, runner: Seq2SeqModelRunner) {
        val previous = backendRef.getAndSet(LoadedBackend(tokenizer, runner))
        previous?.runner?.release()
        _isReady.value = true
    }

    fun loadFromDirectory(
        modelDir: File,
        numThreads: Int = recommendedThreads(),
    ): Boolean {
        if (!isModelInstalled(modelDir)) {
            _isReady.value = false
            return false
        }
        return runCatching {
            val tokenizer = SentencePieceUnigramTokenizer.fromFile(File(modelDir, activeSpec.tokenizerRelativePath))
            val runner = runnerFactory(
                File(modelDir, activeSpec.encoderRelativePath),
                File(modelDir, activeSpec.decoderRelativePath),
                numThreads.coerceIn(1, 2),
            )
            val previous = backendRef.getAndSet(LoadedBackend(tokenizer, runner))
            previous?.runner?.release()
            clearCache()
            _isReady.value = true
            true
        }.getOrElse {
            _isReady.value = false
            false
        }
    }

    suspend fun correctStreaming(committedText: String): String =
        processText(
            text = committedText,
            onlyTerminatedClauses = true,
            timeoutMs = liveTimeoutMs,
        )

    override suspend fun correct(text: String): String =
        processText(
            text = text,
            onlyTerminatedClauses = false,
            timeoutMs = finalTimeoutMs,
        )

    suspend fun correctWithTimeout(text: String, timeoutMs: Long): String =
        processText(
            text = text,
            onlyTerminatedClauses = false,
            timeoutMs = timeoutMs,
        )

    fun cancelPending() {
        activeJobRef.getAndSet(null)?.cancel()
        backendRef.get()?.runner?.cancel()
    }

    fun clearCache() {
        synchronized(cacheLock) {
            clauseCache.clear()
        }
    }

    fun release() {
        cancelPending()
        val backend = backendRef.getAndSet(null)
        backend?.runner?.release()
        clearCache()
        _isReady.value = false
    }

    private suspend fun processText(
        text: String,
        onlyTerminatedClauses: Boolean,
        timeoutMs: Long,
    ): String {
        val backend = backendRef.get() ?: return text
        if (text.isBlank()) return text

        val segments = ClauseSplitter.split(text)
        if (segments.isEmpty()) return text

        val sb = StringBuilder(text.length + 16)
        for (segment in segments) {
            sb.append(segment.leadingWhitespace)
            val body = segment.body
            if (body.isEmpty()) {
                sb.append(segment.trailingWhitespace)
                continue
            }

            val cached = synchronized(cacheLock) { clauseCache[body] }
            if (cached != null) {
                recordCacheHit()
                sb.append(cached)
            } else if (onlyTerminatedClauses && !segment.isTerminated) {
                sb.append(body)
            } else {
                val corrected = runClauseWithTimeout(backend, body, timeoutMs)
                sb.append(corrected)
            }
            sb.append(segment.trailingWhitespace)
        }
        return sb.toString()
    }

    private suspend fun runClauseWithTimeout(
        backend: LoadedBackend,
        rawClause: String,
        timeoutMs: Long,
    ): String {
        val startedAt = nowMs()
        val prompt = activeSpec.promptPrefix + rawClause
        val inputIds = backend.tokenizer.encode(prompt, addEos = true)
        if (inputIds.isEmpty() || inputIds.size > activeSpec.maxInputTokens) {
            return rawClause
        }
        val maxNewTokens = min(
            activeSpec.maxNewTokens,
            (inputIds.size * 1.4).toInt() + 12,
        ).coerceAtLeast(1)

        var outputIds: LongArray? = null
        val completed = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            coroutineScope {
                val job = launch(inferenceDispatcher) {
                    outputIds = try {
                        backend.runner.generate(
                            inputIds = inputIds,
                            decoderStartTokenId = activeSpec.decoderStartTokenId,
                            eosTokenId = activeSpec.eosTokenId,
                            maxNewTokens = maxNewTokens,
                        )
                    } catch (_: Throwable) {
                        null
                    }
                }
                activeJobRef.set(job)
                job.invokeOnCompletion { cause ->
                    if (cause != null) {
                        backend.runner.cancel()
                    }
                    activeJobRef.compareAndSet(job, null)
                }
                job.join()
                true
            }
        }

        val elapsed = (nowMs() - startedAt).coerceAtLeast(0L)
        if (completed == null) {
            backend.runner.cancel()
            recordTimeout(elapsed)
            return rawClause
        }

        val ids = outputIds ?: run {
            recordLatency(elapsed)
            return rawClause
        }

        val decoded = backend.tokenizer.decode(ids, skipSpecialTokens = true).trim()
        val accepted = EditGuard.shouldAccept(rawClause, decoded)
        val result = if (accepted) decoded else rawClause

        if (!accepted) {
            recordRejectedEdit(elapsed)
        } else {
            recordMiss(elapsed)
        }

        synchronized(cacheLock) {
            clauseCache[rawClause] = result
        }
        return result
    }

    private fun recordCacheHit() {
        _telemetry.value = _telemetry.value.copy(cacheHits = _telemetry.value.cacheHits + 1L)
    }

    private fun recordMiss(latencyMs: Long) {
        val current = _telemetry.value
        _telemetry.value = current.copy(
            lastLatencyMs = latencyMs,
            cacheMisses = current.cacheMisses + 1L,
        )
    }

    private fun recordTimeout(latencyMs: Long) {
        val current = _telemetry.value
        _telemetry.value = current.copy(
            lastLatencyMs = latencyMs,
            timeouts = current.timeouts + 1L,
        )
    }

    private fun recordRejectedEdit(latencyMs: Long) {
        val current = _telemetry.value
        _telemetry.value = current.copy(
            lastLatencyMs = latencyMs,
            cacheMisses = current.cacheMisses + 1L,
            rejectedEdits = current.rejectedEdits + 1L,
        )
    }

    private fun recordLatency(latencyMs: Long) {
        _telemetry.value = _telemetry.value.copy(lastLatencyMs = latencyMs)
    }

    companion object {
        const val DEFAULT_LIVE_TIMEOUT_MS: Long = 250L
        const val DEFAULT_FINAL_TIMEOUT_MS: Long = 400L
        const val DEFAULT_MAX_CACHE_ENTRIES: Int = 128

        fun recommendedThreads(): Int = runCatching {
            SocRuntimeOptimizer.detectCurrentProfile(
                engineKind = EngineKind.OFFLINE_COHERE,
                quantization = Quantization.INT8,
            ).numThreads.coerceIn(1, 2)
        }.getOrDefault(2)
    }
}

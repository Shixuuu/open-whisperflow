package org.openwhisperflow.app.asr

import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.MonotonicClock

data class WindowedTranscriptUpdate(
    val committedPrefix: String,
    val partialTail: String,
    val fullText: String,
)

class IncrementalWindowDecoder(
    private val decodeWindow: (FloatArray) -> String,
    private val clock: MonotonicClock,
    private val decodeIntervalMs: Long = DEFAULT_DECODE_INTERVAL_MS,
    private val minDecodeSamples: Int = DEFAULT_MIN_DECODE_SAMPLES,
    private val maxSegmentSamples: Int = DEFAULT_MAX_SEGMENT_SAMPLES,
    private val checkpointPauseMs: Long = DEFAULT_CHECKPOINT_PAUSE_MS,
    private val agreementPasses: Int = DEFAULT_AGREEMENT_PASSES,
    private val maxAdaptiveIntervalMs: Long = DEFAULT_MAX_ADAPTIVE_INTERVAL_MS,
    private val preRollSamples: Int = DEFAULT_PRE_ROLL_SAMPLES,
) {
    init {
        require(decodeIntervalMs >= 0L) { "decodeIntervalMs must be non-negative" }
        require(minDecodeSamples >= 0) { "minDecodeSamples must be non-negative" }
        require(maxSegmentSamples > 0) { "maxSegmentSamples must be positive" }
        require(checkpointPauseMs >= 0L) { "checkpointPauseMs must be non-negative" }
        require(agreementPasses >= 2) { "agreementPasses must be at least 2" }
        require(preRollSamples >= 0) { "preRollSamples must be non-negative" }
    }

    private var segmentSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
    private var segmentSize = 0
    private val preRollBuffer = FloatArray(preRollSamples.coerceAtLeast(0))
    private var preRollWriteIndex = 0
    private var preRollCount = 0
    private var hasSpeechBeenDetected = false
    private var rolledCommittedWords = ArrayList<String>()
    private var activeCommittedWords = ArrayList<String>()
    private var recentPasses = ArrayDeque<List<String>>()
    private var lastDecodedSampleCount = 0
    private var lastDecodeAtMs = NOT_SET_MS
    private var sessionStartedAtMs = NOT_SET_MS
    private var lastSpeechAtMs = NOT_SET_MS
    private var lastEmittedUpdate: WindowedTranscriptUpdate? = null
    private var speechSeenSinceLastDecode = false

    var lastDecodeMs: Long = 0L
        private set
    var ewmaDecodeMs: Double = 0.0
        private set
    var lastRtf: Float = 0f
        private set
    var lastTtftMs: Long? = null
        private set
    var checkpointCount: Int = 0
        private set

    val bufferedSampleCount: Int
        get() = segmentSize

    val lastUpdate: WindowedTranscriptUpdate?
        get() = lastEmittedUpdate

    val effectiveDecodeIntervalMs: Long
        get() {
            if (decodeIntervalMs == 0L || ewmaDecodeMs <= 0.0) return decodeIntervalMs
            val adaptive = (ewmaDecodeMs * ADAPTIVE_HEADROOM_FACTOR).toLong()
            return maxOf(decodeIntervalMs, adaptive).coerceAtMost(maxAdaptiveIntervalMs)
        }

    fun start() {
        reset()
        sessionStartedAtMs = clock.nowMs()
    }

    fun acceptAudio(
        samples: FloatArray,
        sampleRate: Int = AUDIO_SAMPLE_RATE_HZ,
        isSpeechActive: Boolean = true,
    ): WindowedTranscriptUpdate? {
        val nowMs = clock.nowMs()
        if (sessionStartedAtMs == NOT_SET_MS) {
            sessionStartedAtMs = nowMs
        }

        if (samples.isNotEmpty()) {
            if (!hasSpeechBeenDetected) {
                if (!isSpeechActive) {
                    writePreRoll(samples)
                    return null
                }
                hasSpeechBeenDetected = true
                flushPreRollIntoSegment()
            }
            appendSamples(samples)
            if (isSpeechActive) {
                speechSeenSinceLastDecode = true
                lastSpeechAtMs = nowMs
            }
        } else if (!hasSpeechBeenDetected) {
            return null
        }

        if (segmentSize >= maxSegmentSamples) {
            checkpointSegment(allowReuseWithoutDecode = false)
        } else if (
            !isSpeechActive &&
            !speechSeenSinceLastDecode &&
            activeCommittedWords.isNotEmpty() &&
            lastSpeechAtMs != NOT_SET_MS &&
            nowMs - lastSpeechAtMs >= checkpointPauseMs &&
            segmentSize >= MIN_CHECKPOINT_SAMPLES
        ) {
            checkpointSegment(allowReuseWithoutDecode = true)
            return null
        }

        if (segmentSize < minDecodeSamples) return null
        if (segmentSize == lastDecodedSampleCount) return null

        val intervalMs = effectiveDecodeIntervalMs
        if (lastDecodeAtMs != NOT_SET_MS && nowMs - lastDecodeAtMs < intervalMs) {
            return null
        }

        val shouldDecode = isSpeechActive || speechSeenSinceLastDecode
        if (!shouldDecode) return null

        return runWindowDecode(nowMs, sampleRate)
    }

    fun flushFinal(): String {
        val currentText = if (hasSpeechBeenDetected && segmentSize > 0) {
            val decodeStart = clock.nowMs()
            val text = decodeWindow(segmentSamples.copyOf(segmentSize)).trim()
            val decodeEnd = clock.nowMs()
            recordDecodeTiming((decodeEnd - decodeStart).coerceAtLeast(0L), segmentSize, AUDIO_SAMPLE_RATE_HZ)
            text
        } else {
            ""
        }
        val rolledPrefix = rolledCommittedWords.joinToString(" ").trim()
        val finalText = when {
            rolledPrefix.isEmpty() -> currentText
            currentText.isEmpty() -> rolledPrefix
            else -> "$rolledPrefix $currentText"
        }

        val update = if (finalText.isNotEmpty()) {
            WindowedTranscriptUpdate(
                committedPrefix = finalText,
                partialTail = "",
                fullText = finalText,
            )
        } else {
            null
        }

        val savedLastDecodeMs = lastDecodeMs
        val savedEwmaMs = ewmaDecodeMs
        val savedRtf = lastRtf
        val savedTtftMs = lastTtftMs
        val savedCheckpoints = checkpointCount

        reset()
        lastDecodeMs = savedLastDecodeMs
        ewmaDecodeMs = savedEwmaMs
        lastRtf = savedRtf
        lastTtftMs = savedTtftMs
        checkpointCount = savedCheckpoints
        lastEmittedUpdate = update
        return finalText
    }

    fun reset() {
        segmentSize = 0
        preRollWriteIndex = 0
        preRollCount = 0
        hasSpeechBeenDetected = false
        rolledCommittedWords.clear()
        activeCommittedWords.clear()
        recentPasses.clear()
        lastDecodedSampleCount = 0
        lastDecodeAtMs = NOT_SET_MS
        sessionStartedAtMs = NOT_SET_MS
        lastSpeechAtMs = NOT_SET_MS
        lastEmittedUpdate = null
        speechSeenSinceLastDecode = false
        lastDecodeMs = 0L
        ewmaDecodeMs = 0.0
        lastRtf = 0f
        lastTtftMs = null
        checkpointCount = 0
    }

    private fun runWindowDecode(nowMs: Long, sampleRate: Int): WindowedTranscriptUpdate? {
        val snapshot = segmentSamples.copyOf(segmentSize)
        val decodeStartMs = clock.nowMs()
        val rawText = decodeWindow(snapshot).trim()
        val decodeEndMs = clock.nowMs()
        val elapsedMs = (decodeEndMs - decodeStartMs).coerceAtLeast(0L)
        recordDecodeTiming(elapsedMs, snapshot.size, sampleRate)

        lastDecodeAtMs = decodeEndMs
        lastDecodedSampleCount = segmentSize
        speechSeenSinceLastDecode = false

        val words = tokenize(rawText)
        if (words.isEmpty()) {
            return null
        }

        if (lastTtftMs == null && sessionStartedAtMs != NOT_SET_MS) {
            lastTtftMs = (decodeEndMs - sessionStartedAtMs).coerceAtLeast(0L)
        }

        recentPasses.addLast(words)
        while (recentPasses.size > agreementPasses) {
            recentPasses.removeFirst()
        }

        if (recentPasses.size == agreementPasses) {
            val agreedPrefixLength = commonPrefixAcrossPasses(recentPasses)
            if (agreedPrefixLength > activeCommittedWords.size) {
                val referencePass = recentPasses.last()
                for (index in activeCommittedWords.size until agreedPrefixLength) {
                    activeCommittedWords.add(referencePass[index])
                }
            }
        }

        val tailStart = minOf(activeCommittedWords.size, words.size)
        val tailWords = if (
            activeCommittedWords.size <= words.size &&
            hasMatchingPrefix(words, activeCommittedWords)
        ) {
            words.subList(activeCommittedWords.size, words.size)
        } else if (tailStart < words.size) {
            words.subList(tailStart, words.size)
        } else {
            emptyList()
        }

        val committedWords = ArrayList<String>(rolledCommittedWords.size + activeCommittedWords.size)
        committedWords.addAll(rolledCommittedWords)
        committedWords.addAll(activeCommittedWords)

        val committedPrefix = committedWords.joinToString(" ")
        val partialTail = tailWords.joinToString(" ")
        val fullText = when {
            committedPrefix.isEmpty() -> partialTail
            partialTail.isEmpty() -> committedPrefix
            else -> "$committedPrefix $partialTail"
        }

        val update = WindowedTranscriptUpdate(
            committedPrefix = committedPrefix,
            partialTail = partialTail,
            fullText = fullText,
        )
        if (update == lastEmittedUpdate) {
            return null
        }
        lastEmittedUpdate = update
        return update
    }

    private fun checkpointSegment(allowReuseWithoutDecode: Boolean) {
        val words = if (allowReuseWithoutDecode && recentPasses.isNotEmpty()) {
            recentPasses.last().toList()
        } else {
            val snapshot = segmentSamples.copyOf(segmentSize)
            val decoded = decodeWindow(snapshot).trim()
            tokenize(decoded)
        }
        if (words.isNotEmpty()) {
            rolledCommittedWords.addAll(words)
        } else if (activeCommittedWords.isNotEmpty()) {
            rolledCommittedWords.addAll(activeCommittedWords)
        }
        activeCommittedWords.clear()
        recentPasses.clear()
        segmentSize = 0
        preRollWriteIndex = 0
        preRollCount = 0
        hasSpeechBeenDetected = false
        lastDecodedSampleCount = 0
        lastDecodeAtMs = NOT_SET_MS
        speechSeenSinceLastDecode = false
        checkpointCount++

        val rolledText = rolledCommittedWords.joinToString(" ")
        if (rolledText.isNotEmpty()) {
            lastEmittedUpdate = WindowedTranscriptUpdate(
                committedPrefix = rolledText,
                partialTail = "",
                fullText = rolledText,
            )
        }
    }

    private fun recordDecodeTiming(elapsedMs: Long, sampleCount: Int, sampleRate: Int) {
        lastDecodeMs = elapsedMs
        if (elapsedMs > 0L) {
            ewmaDecodeMs = if (ewmaDecodeMs <= 0.0) {
                elapsedMs.toDouble()
            } else {
                ewmaDecodeMs + EWMA_ALPHA * (elapsedMs.toDouble() - ewmaDecodeMs)
            }
        }
        val audioMs = (sampleCount * 1000.0) / sampleRate.coerceAtLeast(1)
        lastRtf = if (audioMs > 0.0) (elapsedMs / audioMs).toFloat() else 0f
    }

    private fun writePreRoll(samples: FloatArray) {
        if (preRollBuffer.isEmpty() || samples.isEmpty()) return
        val capacity = preRollBuffer.size
        if (samples.size >= capacity) {
            val start = samples.size - capacity
            System.arraycopy(samples, start, preRollBuffer, 0, capacity)
            preRollWriteIndex = 0
            preRollCount = capacity
            return
        }
        val firstPart = minOf(samples.size, capacity - preRollWriteIndex)
        System.arraycopy(samples, 0, preRollBuffer, preRollWriteIndex, firstPart)
        val remaining = samples.size - firstPart
        if (remaining > 0) {
            System.arraycopy(samples, firstPart, preRollBuffer, 0, remaining)
        }
        preRollWriteIndex = (preRollWriteIndex + samples.size) % capacity
        preRollCount = minOf(preRollCount + samples.size, capacity)
    }

    private fun flushPreRollIntoSegment() {
        if (preRollCount <= 0 || preRollBuffer.isEmpty()) return
        val ordered = FloatArray(preRollCount)
        val capacity = preRollBuffer.size
        val start = (preRollWriteIndex - preRollCount + capacity) % capacity
        val firstPart = minOf(preRollCount, capacity - start)
        System.arraycopy(preRollBuffer, start, ordered, 0, firstPart)
        val remaining = preRollCount - firstPart
        if (remaining > 0) {
            System.arraycopy(preRollBuffer, 0, ordered, firstPart, remaining)
        }
        appendSamples(ordered)
        preRollWriteIndex = 0
        preRollCount = 0
    }

    private fun appendSamples(samples: FloatArray) {
        val needed = segmentSize + samples.size
        if (needed > segmentSamples.size) {
            var nextCapacity = maxOf(segmentSamples.size * 2, INITIAL_BUFFER_CAPACITY)
            while (nextCapacity < needed) {
                nextCapacity *= 2
            }
            segmentSamples = segmentSamples.copyOf(nextCapacity)
        }
        System.arraycopy(samples, 0, segmentSamples, segmentSize, samples.size)
        segmentSize = needed
    }

    private fun commonPrefixAcrossPasses(passes: ArrayDeque<List<String>>): Int {
        val first = passes.first()
        var prefix = first.size
        for (pass in passes) {
            val limit = minOf(prefix, pass.size)
            var index = 0
            while (index < limit && first[index] == pass[index]) {
                index++
            }
            prefix = index
            if (prefix == 0) return 0
        }
        return prefix
    }

    private fun hasMatchingPrefix(words: List<String>, prefix: List<String>): Boolean {
        if (prefix.size > words.size) return false
        for (index in prefix.indices) {
            if (words[index] != prefix[index]) return false
        }
        return true
    }

    private fun tokenize(text: String): List<String> {
        val trimmed = text.trim()
        return if (trimmed.isEmpty()) emptyList() else trimmed.split(WHITESPACE)
    }

    companion object {
        const val DEFAULT_DECODE_INTERVAL_MS = 350L
        const val DEFAULT_MIN_DECODE_SAMPLES = AUDIO_SAMPLE_RATE_HZ / 5
        const val DEFAULT_PRE_ROLL_SAMPLES = AUDIO_SAMPLE_RATE_HZ / 4
        const val DEFAULT_MAX_SEGMENT_SAMPLES = AUDIO_SAMPLE_RATE_HZ * 12
        const val DEFAULT_CHECKPOINT_PAUSE_MS = 900L
        const val DEFAULT_AGREEMENT_PASSES = 2
        const val DEFAULT_MAX_ADAPTIVE_INTERVAL_MS = 1_200L
        private const val MIN_CHECKPOINT_SAMPLES = AUDIO_SAMPLE_RATE_HZ / 2
        private const val INITIAL_BUFFER_CAPACITY = AUDIO_SAMPLE_RATE_HZ * 8
        private const val NOT_SET_MS = Long.MIN_VALUE
        private const val EWMA_ALPHA = 0.35
        private const val ADAPTIVE_HEADROOM_FACTOR = 1.45
        private val WHITESPACE = Regex("\\s+")
    }
}

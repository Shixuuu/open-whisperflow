package org.openwhisperflow.app.core

const val AUDIO_SAMPLE_RATE_HZ = 16_000
const val DEFAULT_SILENCE_TIMEOUT_MS = 5_000L
const val MIN_SILENCE_TIMEOUT_MS = 1_000L
const val MAX_SILENCE_TIMEOUT_MS = 10_000L
const val SILENCE_CUE_THRESHOLD_MS = 1_000L
const val EMPTY_SESSION_DISMISS_MS = 6_000L
const val SETTLE_DISMISS_DELAY_MS = 450L

fun interface MonotonicClock {
    fun nowMs(): Long
}

data class TranscriptToken(
    val index: Int,
    val text: String,
    val isStable: Boolean,
    val enteredAtMs: Long,
    val id: Long = index.toLong(),
)

data class StreamingTranscript(
    val tokens: List<TranscriptToken> = emptyList(),
    val rawText: String = "",
    val nextTokenId: Long = 0L,
) {
    val isEmpty: Boolean
        get() = rawText.isBlank()

    val committedTokens: List<TranscriptToken>
        get() = tokens.filter { it.isStable }

    val liveTailTokens: List<TranscriptToken>
        get() = tokens.filterNot { it.isStable }

    val committedText: String
        get() = committedTokens.joinToString(" ") { it.text }

    val liveTailText: String
        get() = liveTailTokens.joinToString(" ") { it.text }
}

data class AudioMeter(
    val rmsNormalized: Float = 0f,
    val peakNormalized: Float = 0f,
    val isSpeechActive: Boolean = false,
    val sampleTimestampMs: Long = 0L,
)

data class SilenceCountdown(
    val elapsedSilenceMs: Long = 0L,
    val timeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS,
    val armed: Boolean = false,
) {
    val remainingFraction: Float
        get() = if (!armed || timeoutMs <= 0L) {
            1f
        } else {
            (1f - elapsedSilenceMs.toFloat() / timeoutMs).coerceIn(0f, 1f)
        }

    val remainingMs: Long
        get() = if (!armed) timeoutMs else (timeoutMs - elapsedSilenceMs).coerceAtLeast(0L)

    val remainingSeconds: Int
        get() = ((remainingMs + 999L) / 1_000L).toInt().coerceAtLeast(0)

    val shouldShowCue: Boolean
        get() = armed && elapsedSilenceMs >= minOf(SILENCE_CUE_THRESHOLD_MS, timeoutMs / 2L)
}

enum class TriggerSource {
    VOICE_ASSISTANT,
    ASSIST_FALLBACK,
    IN_APP_TEST,
}

enum class OverlayPresentationMode {
    FULL_SCREEN,
    DYNAMIC_ISLAND,
}

enum class FlushReason {
    USER_SEND,
    SILENCE_TIMEOUT,
}

enum class DeliveryMode {
    ACCESSIBILITY_NODE,
    CLIPBOARD_FALLBACK,
    EMPTY_DISMISS,
}

enum class DismissReason {
    USER_CANCEL,
    SILENCE_EMPTY,
    SYSTEM_HIDE,
    ERROR,
}

sealed interface EngineState {
    data object Cold : EngineState
    data class Warming(val modelId: ModelId) : EngineState
    data class Prewarmed(val modelId: ModelId, val kind: EngineKind) : EngineState
    data class Failed(val modelId: ModelId, val reason: String) : EngineState
}

sealed interface DictationState {
    data object Idle : DictationState

    data class Armed(
        val trigger: TriggerSource,
        val armedAtMs: Long,
        val captureReady: Boolean = false,
    ) : DictationState

    data class Listening(
        val trigger: TriggerSource,
        val startedAtMs: Long,
        val transcript: StreamingTranscript,
        val silence: SilenceCountdown,
        val lastActivityAtMs: Long = startedAtMs,
        val isSpeechActive: Boolean = false,
    ) : DictationState

    data class Editing(
        val draftText: String,
    ) : DictationState

    data class Finalizing(
        val transcript: StreamingTranscript,
        val reason: FlushReason,
    ) : DictationState

    data class Injecting(
        val text: String,
        val preferredMode: DeliveryMode = DeliveryMode.ACCESSIBILITY_NODE,
    ) : DictationState

    data class Settling(
        val mode: DeliveryMode,
        val message: String?,
        val dismissAtMs: Long,
    ) : DictationState
}

data class DictationMachineState(
    val engine: EngineState = EngineState.Cold,
    val session: DictationState = DictationState.Idle,
    val silenceTimeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS,
)

data class OverlayUiState(
    val session: DictationState = DictationState.Idle,
    val engine: EngineState = EngineState.Cold,
    val activeModelName: String? = null,
    val isReducedMotion: Boolean = false,
    val isEditing: Boolean = session is DictationState.Editing,
    val editableText: String = (session as? DictationState.Editing)?.draftText.orEmpty(),
) {
    val isVisible: Boolean
        get() = session !is DictationState.Idle

    val transcript: StreamingTranscript
        get() = when (session) {
            is DictationState.Listening -> session.transcript
            is DictationState.Finalizing -> session.transcript
            else -> StreamingTranscript()
        }

    val silence: SilenceCountdown
        get() = (session as? DictationState.Listening)?.silence ?: SilenceCountdown()

    val canSend: Boolean
        get() = when (session) {
            is DictationState.Listening -> !session.transcript.isEmpty
            is DictationState.Editing -> session.draftText.isNotBlank()
            else -> false
        }

    val settlingMessage: String?
        get() = (session as? DictationState.Settling)?.message
}

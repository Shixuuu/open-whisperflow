package org.openwhisperflow.app.core

object SilenceTracker {
    fun onActivity(
        countdown: SilenceCountdown,
        arm: Boolean = true,
    ): SilenceCountdown = countdown.copy(
        elapsedSilenceMs = 0L,
        armed = countdown.armed || arm,
    )

    fun tick(
        countdown: SilenceCountdown,
        lastActivityAtMs: Long,
        nowMs: Long,
        isSpeechActive: Boolean,
    ): SilenceCountdown {
        if (isSpeechActive) {
            return countdown.copy(elapsedSilenceMs = 0L, armed = true)
        }
        val elapsed = (nowMs - lastActivityAtMs).coerceAtLeast(0L)
        return countdown.copy(elapsedSilenceMs = elapsed)
    }

    fun shouldAutoSend(countdown: SilenceCountdown, hasTranscript: Boolean): Boolean =
        countdown.armed && hasTranscript && countdown.elapsedSilenceMs >= countdown.timeoutMs

    fun shouldDismissEmpty(
        countdown: SilenceCountdown,
        hasTranscript: Boolean,
        emptyTimeoutMs: Long = EMPTY_SESSION_DISMISS_MS,
    ): Boolean = !hasTranscript && countdown.elapsedSilenceMs >= emptyTimeoutMs
}

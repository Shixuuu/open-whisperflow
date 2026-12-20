package org.openwhisperflow.app.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.OverlayUiState

class LiveUpdateIslandNotifier(
    private val context: Context,
    private val clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
    private val isPermissionGranted: () -> Boolean = { SystemSetupChecker().isPostNotificationsGranted(context) },
    private val minTextUpdateIntervalMs: Long = MIN_TEXT_UPDATE_INTERVAL_MS,
) {

    private var channelCreated = false
    private var isShowing = false
    private var lastKind: SessionKind? = null
    private var lastShortLabel: String? = null
    private var lastBodyText: String? = null
    private var lastPostedAtMs = Long.MIN_VALUE / 2

    fun update(state: OverlayUiState, mode: OverlayPresentationMode) {
        if (mode != OverlayPresentationMode.DYNAMIC_ISLAND || !state.isVisible || !isPermissionGranted()) {
            cancel()
            return
        }

        val kind = state.session.toKind()
        val shortLabel = resolveShortLabel(state)
        val bodyText = resolveBodyText(state)
        val nowMs = clock.nowMs()
        val isStateTransition = !isShowing || kind != lastKind

        if (!isStateTransition) {
            if (bodyText == lastBodyText && shortLabel == lastShortLabel) return
            if (nowMs - lastPostedAtMs < minTextUpdateIntervalMs) return
        }

        ensureChannel()
        val notification = buildNotification(state, shortLabel, bodyText)
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }.onSuccess {
            isShowing = true
            lastKind = kind
            lastShortLabel = shortLabel
            lastBodyText = bodyText
            lastPostedAtMs = nowMs
        }
    }

    fun cancel() {
        if (!isShowing) return
        val manager = context.getSystemService(NotificationManager::class.java)
        runCatching { manager?.cancel(NOTIFICATION_ID) }
        isShowing = false
        lastKind = null
        lastShortLabel = null
        lastBodyText = null
        lastPostedAtMs = Long.MIN_VALUE / 2
    }

    internal fun buildNotification(
        state: OverlayUiState,
        shortLabel: String = resolveShortLabel(state),
        bodyText: String = resolveBodyText(state),
    ): Notification {
        val extras = Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            putString(EXTRA_SHORT_CRITICAL_TEXT, shortLabel)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addExtras(extras)

        val session = state.session
        if (session is DictationState.Listening || session is DictationState.Editing) {
            builder.addAction(
                0,
                ACTION_LABEL_SEND,
                buildActionPendingIntent(LiveUpdateActionReceiver.ACTION_SEND, REQUEST_CODE_SEND),
            )
            builder.addAction(
                0,
                ACTION_LABEL_CANCEL,
                buildActionPendingIntent(LiveUpdateActionReceiver.ACTION_CANCEL, REQUEST_CODE_CANCEL),
            )
        }

        return builder.build()
    }

    private fun buildActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, LiveUpdateActionReceiver::class.java).apply {
            this.action = action
            setPackage(context.packageName)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        if (channelCreated) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = CHANNEL_DESCRIPTION
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        channelCreated = true
    }

    private fun resolveShortLabel(state: OverlayUiState): String = when (val session = state.session) {
        is DictationState.Armed -> "Live"
        is DictationState.Listening -> if (session.silence.shouldShowCue) {
            "${session.silence.remainingSeconds}s"
        } else {
            "Live"
        }
        is DictationState.Editing -> "Edit"
        is DictationState.Finalizing -> "Send"
        is DictationState.Injecting -> "Send"
        is DictationState.Settling -> "Sent"
        DictationState.Idle -> ""
    }

    private fun resolveBodyText(state: OverlayUiState): String = when (val session = state.session) {
        is DictationState.Armed -> "Listening..."
        is DictationState.Listening -> session.transcript.rawText.ifBlank { "Listening..." }
        is DictationState.Editing -> session.draftText.ifBlank { "Editing draft..." }
        is DictationState.Finalizing -> session.transcript.rawText.ifBlank { "Finalizing..." }
        is DictationState.Injecting -> session.text.ifBlank { "Sending..." }
        is DictationState.Settling -> session.message ?: "Sent"
        DictationState.Idle -> ""
    }

    private fun DictationState.toKind(): SessionKind = when (this) {
        DictationState.Idle -> SessionKind.IDLE
        is DictationState.Armed -> SessionKind.ARMED
        is DictationState.Listening -> SessionKind.LISTENING
        is DictationState.Editing -> SessionKind.EDITING
        is DictationState.Finalizing -> SessionKind.FINALIZING
        is DictationState.Injecting -> SessionKind.INJECTING
        is DictationState.Settling -> SessionKind.SETTLING
    }

    private enum class SessionKind {
        IDLE,
        ARMED,
        LISTENING,
        EDITING,
        FINALIZING,
        INJECTING,
        SETTLING,
    }

    companion object {
        const val CHANNEL_ID = "whisperflow_live_updates"
        const val CHANNEL_NAME = "Live Dictation"
        const val CHANNEL_DESCRIPTION = "Shows live dictation status in the status bar and Live Updates."
        const val NOTIFICATION_TITLE = "Open WhisperFlow"
        const val NOTIFICATION_ID = 4107
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
        const val ACTION_LABEL_SEND = "Send"
        const val ACTION_LABEL_CANCEL = "Cancel"
        const val MIN_TEXT_UPDATE_INTERVAL_MS = 1_000L
        private const val REQUEST_CODE_SEND = 4101
        private const val REQUEST_CODE_CANCEL = 4102
    }
}

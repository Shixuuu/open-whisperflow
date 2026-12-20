package org.openwhisperflow.app.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.openwhisperflow.app.MainActivity
import org.openwhisperflow.app.appContainer
import org.openwhisperflow.app.core.InstalledModelState

/**
 * Quiet special-use foreground service that keeps the local ASR model pre-warmed in RAM
 * even when the user swipes Open WhisperFlow away from Recents.
 *
 * Stops only when the user disables "Keep Model Pre-warmed" or Force Stops the app.
 */
class WhisperFlowKeepAliveService : Service() {

    private var channelCreated = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = applicationContext.appContainer
        if (!container.keepPrewarmed.value || !hasInstalledActiveModel(container)) {
            stopForegroundSafely()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val notification = buildNotification()
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess

        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }

        val activeId = container.modelRepository.activeModelId.value
        if (activeId != null) {
            container.dictationCoordinator.prewarmActiveModel(activeId)
        } else {
            container.dictationCoordinator.prewarmActiveModel()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Intentionally stay alive when swiped away from Recents while keepPrewarmed is enabled.
        val container = applicationContext.appContainer
        if (!container.keepPrewarmed.value) {
            stopForegroundSafely()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopForegroundSafely()
        super.onDestroy()
    }

    private fun stopForegroundSafely() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun hasInstalledActiveModel(container: org.openwhisperflow.app.AppContainer): Boolean {
        val activeId = container.modelRepository.activeModelId.value
            ?: container.modelRepository.recommendedModel?.id
            ?: return false
        return container.modelRepository.installedStates.value[activeId] is InstalledModelState.Ready
    }

    private fun ensureChannel() {
        if (channelCreated) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = CHANNEL_DESCRIPTION
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
        channelCreated = true
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(NOTIFICATION_TEXT)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "whisperflow_keep_alive"
        const val CHANNEL_NAME = "Background Ready"
        const val CHANNEL_DESCRIPTION = "Keeps the local speech model warm in RAM for instant power-button dictation."
        const val NOTIFICATION_TITLE = "WhisperFlow ready"
        const val NOTIFICATION_TEXT = "Long-press power to dictate"
        const val NOTIFICATION_ID = 4108
        private const val REQUEST_CODE_OPEN_APP = 4109

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, WhisperFlowKeepAliveService::class.java)
            runCatching {
                ContextCompat.startForegroundService(appContext, intent)
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, WhisperFlowKeepAliveService::class.java)
            runCatching {
                appContext.stopService(intent)
            }
        }
    }
}

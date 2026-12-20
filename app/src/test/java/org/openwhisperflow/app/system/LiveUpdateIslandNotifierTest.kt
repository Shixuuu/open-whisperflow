package org.openwhisperflow.app.system

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.SilenceCountdown
import org.openwhisperflow.app.core.StreamingTranscript
import org.openwhisperflow.app.core.TriggerSource
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveUpdateIslandNotifierTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun buildsCompliantPromotedOngoingNotificationWithoutRemoteViewsOrColorized() {
        val notifier = LiveUpdateIslandNotifier(
            context = context,
            isPermissionGranted = { true },
        )
        val state = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 0L,
                transcript = StreamingTranscript(rawText = "Hello live updates"),
                silence = SilenceCountdown(elapsedSilenceMs = 0L, timeoutMs = 5_000L, armed = false),
            ),
        )

        val notification = notifier.buildNotification(state)

        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        assertFalse((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
        assertEquals(LiveUpdateIslandNotifier.NOTIFICATION_TITLE, notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Hello live updates", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals("Hello live updates", notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
        assertTrue(notification.extras.getBoolean(LiveUpdateIslandNotifier.EXTRA_REQUEST_PROMOTED_ONGOING, false))
        assertEquals("Live", notification.extras.getString(LiveUpdateIslandNotifier.EXTRA_SHORT_CRITICAL_TEXT))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_COLORIZED, false))
        assertNull(notification.contentView)
        assertNull(notification.bigContentView)
        assertNull(notification.headsUpContentView)
        assertEquals(NotificationCompat.CATEGORY_STATUS, notification.category)

        assertEquals(2, notification.actions.size)
        assertEquals("Send", notification.actions[0].title.toString())
        assertEquals("Cancel", notification.actions[1].title.toString())
        val sendShadow = shadowOf(notification.actions[0].actionIntent)
        val cancelShadow = shadowOf(notification.actions[1].actionIntent)
        assertEquals(LiveUpdateActionReceiver.ACTION_SEND, sendShadow.savedIntent.action)
        assertEquals(LiveUpdateActionReceiver.ACTION_CANCEL, cancelShadow.savedIntent.action)
    }

    @Test
    fun mapsShortCriticalTextAcrossSessionStates() {
        val notifier = LiveUpdateIslandNotifier(
            context = context,
            isPermissionGranted = { true },
        )

        val countdownState = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 0L,
                transcript = StreamingTranscript(rawText = "Testing countdown"),
                silence = SilenceCountdown(elapsedSilenceMs = 2_100L, timeoutMs = 5_000L, armed = true),
            ),
        )
        assertEquals(
            "3s",
            notifier.buildNotification(countdownState).extras.getString(LiveUpdateIslandNotifier.EXTRA_SHORT_CRITICAL_TEXT),
        )

        val editingState = OverlayUiState(session = DictationState.Editing(draftText = "Draft"))
        assertEquals(
            "Edit",
            notifier.buildNotification(editingState).extras.getString(LiveUpdateIslandNotifier.EXTRA_SHORT_CRITICAL_TEXT),
        )

        val settlingState = OverlayUiState(
            session = DictationState.Settling(
                mode = DeliveryMode.ACCESSIBILITY_NODE,
                message = "Inserted",
                dismissAtMs = 500L,
            ),
        )
        val settlingNotification = notifier.buildNotification(settlingState)
        assertEquals(
            "Sent",
            settlingNotification.extras.getString(LiveUpdateIslandNotifier.EXTRA_SHORT_CRITICAL_TEXT),
        )
        assertTrue(settlingNotification.actions == null || settlingNotification.actions.isEmpty())
    }

    @Test
    fun throttlesTextUpdatesPostsTransitionsImmediatelyAndCancelsOnIdle() {
        var nowMs = 1_000L
        val notifier = LiveUpdateIslandNotifier(
            context = context,
            clock = MonotonicClock { nowMs },
            isPermissionGranted = { true },
            minTextUpdateIntervalMs = 1_000L,
        )
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(notificationManager)

        fun listening(text: String) = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 0L,
                transcript = StreamingTranscript(rawText = text),
                silence = SilenceCountdown(),
            ),
        )

        notifier.update(listening("One"), OverlayPresentationMode.DYNAMIC_ISLAND)
        assertEquals(1, shadowNm.allNotifications.size)
        assertEquals(
            "One",
            shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID).extras
                .getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )

        val channel = notificationManager.getNotificationChannel(LiveUpdateIslandNotifier.CHANNEL_ID)
        assertNotNull(channel)
        assertTrue(channel.importance > NotificationManager.IMPORTANCE_MIN)

        nowMs += 400L
        notifier.update(listening("One two"), OverlayPresentationMode.DYNAMIC_ISLAND)
        assertEquals(
            "One",
            shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID).extras
                .getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )

        nowMs += 600L
        notifier.update(listening("One two three"), OverlayPresentationMode.DYNAMIC_ISLAND)
        assertEquals(
            "One two three",
            shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID).extras
                .getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )

        nowMs += 100L
        notifier.update(
            OverlayUiState(session = DictationState.Editing(draftText = "Edited")),
            OverlayPresentationMode.DYNAMIC_ISLAND,
        )
        assertEquals(
            "Edit",
            shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID).extras
                .getString(LiveUpdateIslandNotifier.EXTRA_SHORT_CRITICAL_TEXT),
        )

        notifier.update(OverlayUiState(session = DictationState.Idle), OverlayPresentationMode.DYNAMIC_ISLAND)
        assertNull(shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID))
    }

    @Test
    fun cancelsWhenFullScreenOrPermissionDenied() {
        var granted = true
        val notifier = LiveUpdateIslandNotifier(
            context = context,
            isPermissionGranted = { granted },
        )
        val shadowNm = shadowOf(context.getSystemService(NotificationManager::class.java))
        val activeState = OverlayUiState(
            session = DictationState.Armed(
                trigger = TriggerSource.VOICE_ASSISTANT,
                armedAtMs = 0L,
            ),
        )

        notifier.update(activeState, OverlayPresentationMode.DYNAMIC_ISLAND)
        assertNotNull(shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID))

        notifier.update(activeState, OverlayPresentationMode.FULL_SCREEN)
        assertNull(shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID))

        notifier.update(activeState, OverlayPresentationMode.DYNAMIC_ISLAND)
        assertNotNull(shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID))

        granted = false
        notifier.update(activeState, OverlayPresentationMode.DYNAMIC_ISLAND)
        assertNull(shadowNm.getNotification(LiveUpdateIslandNotifier.NOTIFICATION_ID))
    }
}

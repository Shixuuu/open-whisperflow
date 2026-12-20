package org.openwhisperflow.app.system

import android.app.role.RoleManager
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemSetupCheckerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val checker = SystemSetupChecker()

    @Test
    fun promotedNotificationsReportFalseBelowAndroid16() {
        assertFalse(checker.canPostPromotedNotifications(context))
    }

    @Test
    fun defaultDigitalAssistantDetectsRoleManagerHolderWhenSecureSettingsEmpty() {
        val roleManager = context.getSystemService(RoleManager::class.java)
        Settings.Secure.putString(context.contentResolver, "assistant", "")
        Settings.Secure.putString(context.contentResolver, "voice_interaction_service", "")
        assertFalse(checker.isDefaultDigitalAssistant(context))

        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_ASSISTANT)
        assertTrue(checker.isDefaultDigitalAssistant(context))
    }

    @Test
    fun liveUpdateSettingsIntentFallsBackCleanlyBelowAndroid16() {
        val intent = checker.buildLiveUpdateSettingsIntent(context)
        assertTrue(
            intent.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS ||
                intent.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        )
        if (intent.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
            assertEquals(context.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        }
    }
}

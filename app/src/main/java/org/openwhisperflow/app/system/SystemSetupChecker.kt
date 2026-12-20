package org.openwhisperflow.app.system

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

data class SetupStatus(
    val hasMicPermission: Boolean,
    val isDefaultAssistant: Boolean,
    val isAccessibilityEnabled: Boolean,
    val hasNotificationPermission: Boolean = true,
    val canPostPromotedNotifications: Boolean = false,
) {
    val isAllReady: Boolean
        get() = hasMicPermission && isDefaultAssistant && isAccessibilityEnabled
}

class SystemSetupChecker {

    fun check(context: Context): SetupStatus = SetupStatus(
        hasMicPermission = hasRecordAudioPermission(context),
        isDefaultAssistant = isDefaultDigitalAssistant(context),
        isAccessibilityEnabled = isAccessibilityServiceEnabled(context),
        hasNotificationPermission = isPostNotificationsGranted(context),
        canPostPromotedNotifications = canPostPromotedNotifications(context),
    )

    fun hasRecordAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    fun isPostNotificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    fun canPostPromotedNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            val method = nm.javaClass.getMethod("canPostPromotedNotifications")
            method.invoke(nm) as? Boolean ?: false
        }.getOrDefault(false)
    }

    fun isDefaultDigitalAssistant(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && runCatching { roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)) {
                return true
            }
        }
        val resolver = context.contentResolver
        val expectedService = ComponentName(context, WhisperFlowVoiceInteractionService::class.java)
        val assistantSetting = Settings.Secure.getString(resolver, "assistant")
        val voiceInteractionSetting = Settings.Secure.getString(resolver, "voice_interaction_service")
        return matchesComponent(assistantSetting, expectedService, context.packageName) ||
            matchesComponent(voiceInteractionSetting, expectedService, context.packageName)
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val expected = ComponentName(context, WhisperFlowAccessibilityService::class.java)
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val raw = splitter.next()
            val candidate = ComponentName.unflattenFromString(raw)
            if (candidate == expected) return true
        }
        return false
    }

    fun createAssistantSettingsIntent(context: Context): Intent {
        val voiceInput = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        if (voiceInput.resolveActivity(context.packageManager) != null) {
            return voiceInput.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val defaultApps = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        if (defaultApps.resolveActivity(context.packageManager) != null) {
            return defaultApps.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun createAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createAppSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildLiveUpdateSettingsIntent(context: Context): Intent {
        val promotion = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 36 && promotion.resolveActivity(context.packageManager) != null) {
            return promotion
        }
        val appNotifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (appNotifications.resolveActivity(context.packageManager) != null) {
            return appNotifications
        }
        return createAppSettingsIntent(context)
    }

    companion object {
        const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS =
            "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

        internal fun matchesComponent(
            raw: String?,
            expectedService: ComponentName,
            packageName: String,
        ): Boolean {
            if (raw.isNullOrBlank()) return false
            val parsed = ComponentName.unflattenFromString(raw) ?: return raw == packageName
            return parsed == expectedService || parsed.packageName == packageName
        }
    }
}

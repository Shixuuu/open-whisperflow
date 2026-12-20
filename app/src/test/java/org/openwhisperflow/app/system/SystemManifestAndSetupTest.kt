package org.openwhisperflow.app.system

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemManifestAndSetupTest {

    @Test
    fun manifestDeclaresVoiceInteractionAssistAndAccessibilityServices() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("Manifest not found at ${manifestFile.absolutePath}", manifestFile.exists())
        val content = manifestFile.readText()

        assertTrue(content.contains("android.permission.RECORD_AUDIO"))
        assertTrue(content.contains("android.permission.POST_NOTIFICATIONS"))
        assertTrue(content.contains("android.permission.POST_PROMOTED_NOTIFICATIONS"))
        assertTrue(content.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(content.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))
        assertTrue(content.contains("android:name=\".OpenWhisperFlowApp\""))
        assertTrue(content.contains("android:name=\".system.WhisperFlowVoiceInteractionService\""))
        assertTrue(content.contains("android.permission.BIND_VOICE_INTERACTION"))
        assertTrue(content.contains("android.service.voice.VoiceInteractionService"))
        assertTrue(content.contains("@xml/voice_interaction_service"))
        assertTrue(content.contains("android:name=\".system.WhisperFlowVoiceInteractionSessionService\""))
        assertTrue(content.contains("android:name=\".system.WhisperFlowRecognitionService\""))
        assertTrue(content.contains("android.permission.BIND_RECOGNITION_SERVICE"))
        assertTrue(content.contains("android.speech.RecognitionService"))
        assertTrue(content.contains("android:name=\".system.WhisperFlowKeepAliveService\""))
        assertTrue(content.contains("android:foregroundServiceType=\"specialUse\""))
        assertTrue(content.contains("android:stopWithTask=\"false\""))
        assertTrue(content.contains("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"))
        assertTrue(content.contains("android:name=\".system.AssistFallbackActivity\""))
        assertTrue(content.contains("android.intent.action.ASSIST"))
        assertTrue(content.contains("android:name=\".system.WhisperFlowAccessibilityService\""))
        assertTrue(content.contains("android.permission.BIND_ACCESSIBILITY_SERVICE"))
        assertTrue(content.contains("@xml/accessibility_service_config"))
        assertTrue(content.contains("android:name=\".system.LiveUpdateActionReceiver\""))
        assertTrue(content.contains("org.openwhisperflow.app.action.LIVE_UPDATE_SEND"))
        assertTrue(content.contains("org.openwhisperflow.app.action.LIVE_UPDATE_CANCEL"))
        assertFalse(content.contains("SYSTEM_ALERT_WINDOW"))
    }

    @Test
    fun xmlConfigsExistAndReferenceExpectedTargets() {
        val voiceXml = File("src/main/res/xml/voice_interaction_service.xml").readText()
        assertTrue(voiceXml.contains("org.openwhisperflow.app.system.WhisperFlowRecognitionService"))
        assertTrue(voiceXml.contains("org.openwhisperflow.app.system.WhisperFlowVoiceInteractionSessionService"))
        assertTrue(voiceXml.contains("android:supportsAssist=\"true\""))

        val recXml = File("src/main/res/xml/recognition_service.xml").readText()
        assertTrue(recXml.contains("recognition-service"))

        val accXml = File("src/main/res/xml/accessibility_service_config.xml").readText()
        assertTrue(accXml.contains("android:canRetrieveWindowContent=\"true\""))
        assertTrue(accXml.contains("flagRetrieveInteractiveWindows"))
        assertTrue(accXml.contains("flagReportViewIds"))
        assertTrue(accXml.contains("typeViewFocused"))
        assertTrue(accXml.contains("typeViewTextSelectionChanged"))
        assertTrue(accXml.contains("typeWindowStateChanged"))
        assertTrue(accXml.contains("typeWindowContentChanged"))

        val themesXml = File("src/main/res/values/themes.xml").readText()
        assertTrue(themesXml.contains("Theme.OpenWhisperFlow"))
        assertTrue(themesXml.contains("Theme.OpenWhisperFlow.Transparent"))
        assertTrue(themesXml.contains("windowIsTranslucent"))
    }
}

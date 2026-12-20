package org.openwhisperflow.app.system

import android.content.ComponentCallbacks2
import android.service.voice.VoiceInteractionService
import org.openwhisperflow.app.appContainer

class WhisperFlowVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        val container = applicationContext.appContainer
        if (container.keepPrewarmed.value) {
            container.ensureKeepAliveRunning()
            container.dictationCoordinator.prewarmActiveModel()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            applicationContext.appContainer.dictationCoordinator.evictEngine()
        }
    }
}

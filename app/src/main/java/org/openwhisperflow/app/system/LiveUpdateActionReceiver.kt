package org.openwhisperflow.app.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.openwhisperflow.app.OpenWhisperFlowApp

class LiveUpdateActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? OpenWhisperFlowApp ?: return
        val coordinator = app.appContainer.dictationCoordinator
        when (intent.action) {
            ACTION_SEND -> coordinator.sendNow()
            ACTION_CANCEL -> coordinator.cancelSession()
        }
    }

    companion object {
        const val ACTION_SEND = "org.openwhisperflow.app.action.LIVE_UPDATE_SEND"
        const val ACTION_CANCEL = "org.openwhisperflow.app.action.LIVE_UPDATE_CANCEL"
    }
}

package org.openwhisperflow.app.system

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.openwhisperflow.app.appContainer
import org.openwhisperflow.app.core.TriggerSource
import org.openwhisperflow.app.ui.overlay.DictationOverlayContent

class AssistFallbackActivity : ComponentActivity() {

    private var sawActiveSession = false

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
        )
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED,
        )
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val coordinator = appContainer.dictationCoordinator
        val source = if (intent?.getStringExtra(EXTRA_TRIGGER_SOURCE) == SOURCE_IN_APP_TEST) {
            TriggerSource.IN_APP_TEST
        } else {
            TriggerSource.ASSIST_FALLBACK
        }

        setContent {
            val uiState by coordinator.uiState.collectAsState()
            val audioMeter by coordinator.audioMeter.collectAsState()
            DictationOverlayContent(
                state = uiState,
                audioMeter = audioMeter,
                onSend = coordinator::sendNow,
                onCancel = coordinator::cancelSession,
                onBeginEdit = coordinator::beginEditing,
                onDraftChanged = coordinator::updateDraft,
            )
        }

        coordinator.startSession(source)

        lifecycleScope.launch {
            coordinator.uiState
                .map { it.isEditing }
                .distinctUntilChanged()
                .collect { isEditing ->
                    window.setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                            if (isEditing) {
                                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                            } else {
                                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                            },
                    )
                }
        }

        lifecycleScope.launch {
            coordinator.uiState
                .map { it.isVisible }
                .distinctUntilChanged()
                .collect { visible ->
                    if (visible) {
                        sawActiveSession = true
                    } else if (sawActiveSession) {
                        finishSilently()
                    }
                }
        }
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing.not()) {
            appContainer.dictationCoordinator.onSystemDismissed()
        }
    }

    @Suppress("DEPRECATION")
    private fun finishSilently() {
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_TRIGGER_SOURCE = "trigger_source"
        const val SOURCE_IN_APP_TEST = "in_app_test"

        fun createTestIntent(context: Context): Intent =
            Intent(context, AssistFallbackActivity::class.java).apply {
                putExtra(EXTRA_TRIGGER_SOURCE, SOURCE_IN_APP_TEST)
            }
    }
}

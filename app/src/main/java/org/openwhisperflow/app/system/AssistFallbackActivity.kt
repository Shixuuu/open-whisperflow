package org.openwhisperflow.app.system

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.openwhisperflow.app.appContainer
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.TriggerSource
import org.openwhisperflow.app.ui.overlay.DictationOverlayContent
import org.openwhisperflow.app.ui.overlay.DynamicIslandOverlayContent

class AssistFallbackActivity : ComponentActivity() {

    private var sawActiveSession = false
    private val prepareForDeliveryHandler: suspend () -> Unit = {
        releaseOverlayForDelivery()
    }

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
        applyDisplayCutoutMode(window)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val container = appContainer
        applyStatusBarVisibility(container.overlayPresentationMode.value)
        val coordinator = container.dictationCoordinator
        val source = if (intent?.getStringExtra(EXTRA_TRIGGER_SOURCE) == SOURCE_IN_APP_TEST) {
            TriggerSource.IN_APP_TEST
        } else {
            TriggerSource.ASSIST_FALLBACK
        }

        setContent {
            val uiState by coordinator.uiState.collectAsState()
            val audioMeter by coordinator.audioMeter.collectAsState()
            val presentationMode by container.overlayPresentationMode.collectAsState()
            when (presentationMode) {
                OverlayPresentationMode.DYNAMIC_ISLAND -> DynamicIslandOverlayContent(
                    state = uiState,
                    audioMeter = audioMeter,
                    onSend = coordinator::sendNow,
                    onCancel = coordinator::cancelSession,
                    onBeginEdit = coordinator::beginEditing,
                    onDraftChanged = coordinator::updateDraft,
                )
                OverlayPresentationMode.FULL_SCREEN -> DictationOverlayContent(
                    state = uiState,
                    audioMeter = audioMeter,
                    onSend = coordinator::sendNow,
                    onCancel = coordinator::cancelSession,
                    onBeginEdit = coordinator::beginEditing,
                    onDraftChanged = coordinator::updateDraft,
                )
            }
        }

        coordinator.setPrepareOverlayForDelivery(prepareForDeliveryHandler)
        coordinator.startSession(source)

        lifecycleScope.launch {
            container.overlayPresentationMode.collect { mode ->
                applyStatusBarVisibility(mode)
            }
        }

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
            container.overlayPresentationMode.collect { mode ->
                applyStatusBarVisibility(mode)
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

    override fun onDestroy() {
        appContainer.dictationCoordinator.clearPrepareOverlayForDelivery(prepareForDeliveryHandler)
        super.onDestroy()
    }

    private fun releaseOverlayForDelivery() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        )
        if (!isFinishing) {
            finishSilently()
        }
    }

    private fun applyStatusBarVisibility(mode: OverlayPresentationMode) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (mode == OverlayPresentationMode.DYNAMIC_ISLAND) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun applyDisplayCutoutMode(window: android.view.Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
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

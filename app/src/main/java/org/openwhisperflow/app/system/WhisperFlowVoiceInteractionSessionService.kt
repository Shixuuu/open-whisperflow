package org.openwhisperflow.app.system

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.openwhisperflow.app.appContainer
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.TriggerSource
import org.openwhisperflow.app.ui.overlay.DictationOverlayContent
import org.openwhisperflow.app.ui.overlay.DynamicIslandOverlayContent

class WhisperFlowVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        WhisperFlowVoiceInteractionSession(this)
}

class WhisperFlowVoiceInteractionSession(
    context: Context,
) : VoiceInteractionSession(context) {

    private val lifecycleOwner = ComposeOverlayLifecycleOwner()
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dismissJob: Job? = null
    private var editingWindowJob: Job? = null
    private var sessionShown = false
    private val prepareForDeliveryHandler: suspend () -> Unit = {
        releaseOverlayForDelivery()
    }

    override fun onCreate() {
        super.onCreate()
        lifecycleOwner.onCreate()
        configureTransparentWindow()
    }

    override fun onCreateContentView(): View {
        val container = context.appContainer
        val coordinator = container.dictationCoordinator
        return ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            lifecycleOwner.attachTo(this)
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
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        configureTransparentWindow()
        lifecycleOwner.onResume()
        sessionShown = true

        val coordinator = context.appContainer.dictationCoordinator
        coordinator.setPrepareOverlayForDelivery(prepareForDeliveryHandler)
        dismissJob?.cancel()
        editingWindowJob?.cancel()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        editingWindowJob = sessionScope.launch {
            coordinator.uiState
                .map { it.isEditing }
                .distinctUntilChanged()
                .collect { isEditing ->
                    configureTransparentWindow(isEditing = isEditing)
                }
        }
        dismissJob = sessionScope.launch {
            var sawActive = false
            coordinator.uiState
                .map { it.isVisible }
                .distinctUntilChanged()
                .collect { visible ->
                    if (visible) {
                        sawActive = true
                    } else if (sawActive && sessionShown) {
                        hide()
                    }
                }
        }
    }

    override fun onHide() {
        sessionShown = false
        dismissJob?.cancel()
        dismissJob = null
        editingWindowJob?.cancel()
        editingWindowJob = null
        lifecycleOwner.onStop()
        val coordinator = context.appContainer.dictationCoordinator
        coordinator.clearPrepareOverlayForDelivery(prepareForDeliveryHandler)
        coordinator.onSystemDismissed()
        super.onHide()
    }

    override fun onDestroy() {
        sessionShown = false
        dismissJob?.cancel()
        editingWindowJob?.cancel()
        context.appContainer.dictationCoordinator.clearPrepareOverlayForDelivery(prepareForDeliveryHandler)
        sessionScope.cancel()
        lifecycleOwner.onDestroy()
        super.onDestroy()
    }

    private fun releaseOverlayForDelivery() {
        val w = window?.window
        if (w != null) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(w.decorView.windowToken, 0)
            w.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            )
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        if (sessionShown) {
            hide()
        }
    }

    @Suppress("DEPRECATION")
    private fun configureTransparentWindow(isEditing: Boolean = false) {
        val w = window?.window ?: return
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        w.setGravity(Gravity.FILL)
        w.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
        )
        if (isEditing) {
            w.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            w.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE,
            )
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            w.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            w.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED,
            )
        }
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = Color.TRANSPARENT
        applyDisplayCutoutMode(w)
        WindowCompat.setDecorFitsSystemWindows(w, false)
        val controller = WindowCompat.getInsetsController(w, w.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (context.appContainer.overlayPresentationMode.value == OverlayPresentationMode.DYNAMIC_ISLAND) {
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
}

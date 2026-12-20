package org.openwhisperflow.app.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.OverlayUiState

@Composable
fun DictationOverlayContent(
    state: OverlayUiState,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
    onBeginEdit: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
) {
    DictationOverlayFrame(
        state = state,
        audioMeter = null,
        onSend = onSend,
        onCancel = onCancel,
        modifier = modifier,
        animationTimeMsOverride = animationTimeMsOverride,
        onBeginEdit = onBeginEdit,
        onDraftChanged = onDraftChanged,
    )
}

@Composable
fun DictationOverlayContent(
    state: OverlayUiState,
    audioMeter: AudioMeter,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
    onBeginEdit: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
) {
    DictationOverlayFrame(
        state = state,
        audioMeter = audioMeter,
        onSend = onSend,
        onCancel = onCancel,
        modifier = modifier,
        animationTimeMsOverride = animationTimeMsOverride,
        onBeginEdit = onBeginEdit,
        onDraftChanged = onDraftChanged,
    )
}

@Composable
internal fun DictationOverlayFrame(
    state: OverlayUiState,
    audioMeter: AudioMeter?,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
    onBeginEdit: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
) {
    val session = state.session
    val isSpeechActive = !state.isEditing && (
        audioMeter?.isSpeechActive
            ?: ((session as? DictationState.Listening)?.isSpeechActive == true)
        )
    val rmsNormalized = if (state.isEditing) {
        0.10f
    } else {
        audioMeter?.rmsNormalized ?: if (isSpeechActive) 0.72f else 0.08f
    }

    val borderMode = when (session) {
        is DictationState.Listening -> if (isSpeechActive) WaveBorderMode.SPEAKING else WaveBorderMode.LISTENING
        is DictationState.Editing -> WaveBorderMode.IDLE
        is DictationState.Armed -> WaveBorderMode.IDLE
        is DictationState.Finalizing, is DictationState.Injecting -> WaveBorderMode.FINALIZING
        is DictationState.Settling -> WaveBorderMode.SETTLING
        DictationState.Idle -> WaveBorderMode.IDLE
    }

    val scrimBrush = remember {
        Brush.verticalGradient(
            0f to OverlayPalette.BottomScrimTop,
            0.34f to OverlayPalette.BottomScrimSoft,
            0.70f to OverlayPalette.BottomScrimMid,
            1f to OverlayPalette.BottomScrimBottom,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            ),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(if (state.isEditing) 0.34f else 0.28f)
                .background(scrimBrush),
        )

        DotWaveBorder(
            rmsNormalized = rmsNormalized,
            isSpeechActive = isSpeechActive,
            mode = borderMode,
            isReducedMotion = state.isReducedMotion,
            animationTimeMsOverride = animationTimeMsOverride,
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
        ) {
            StreamingTranscriptBar(
                state = state,
                isReducedMotion = state.isReducedMotion,
                animationTimeMsOverride = animationTimeMsOverride,
                onBeginEdit = onBeginEdit,
                onDraftChanged = onDraftChanged,
                onSubmitEdit = onSend,
            )

            Spacer(modifier = Modifier.height(14.dp))

            OverlayControlBar(
                state = state,
                onSend = onSend,
                onCancel = onCancel,
                animationTimeMsOverride = animationTimeMsOverride,
            )
        }
    }
}

package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.TranscriptToken

private const val TOKEN_FADE_DURATION_MS = 180

@Composable
internal fun StreamingTranscriptBar(
    state: OverlayUiState,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
    modifier: Modifier = Modifier,
) {
    val shadow = remember {
        Shadow(
            color = OverlayPalette.TextShadow,
            offset = Offset(0f, 1.5f),
            blurRadius = 10f,
        )
    }

    val committedStyle = remember(shadow) {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 20.sp,
            lineHeight = 28.sp,
            color = OverlayPalette.TextCommitted,
            shadow = shadow,
        )
    }

    val liveTailStyle = remember(shadow) {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = 20.sp,
            lineHeight = 28.sp,
            color = OverlayPalette.TextLiveTail,
            shadow = shadow,
        )
    }

    val hintStyle = remember(shadow) {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = OverlayPalette.TextHint,
            shadow = shadow,
        )
    }

    val session = state.session
    val transcript = state.transcript
    val allTokens = remember(transcript.committedTokens, transcript.liveTailTokens) {
        transcript.committedTokens + transcript.liveTailTokens
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomStart,
    ) {
        when {
            session is DictationState.Settling && !session.message.isNullOrBlank() -> {
                Text(
                    text = session.message,
                    style = hintStyle.copy(
                        color = OverlayPalette.TextSettling,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            session is DictationState.Injecting && session.text.isNotBlank() -> {
                Text(
                    text = session.text,
                    style = committedStyle.copy(color = OverlayPalette.TextCommitted.copy(alpha = 0.88f)),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            allTokens.isNotEmpty() -> {
                TokenStreamFlow(
                    tokens = allTokens,
                    committedStyle = committedStyle,
                    liveTailStyle = liveTailStyle,
                    isReducedMotion = isReducedMotion,
                    animationTimeMsOverride = animationTimeMsOverride,
                )
            }

            state.engine is EngineState.Failed -> {
                Text(
                    text = "Model unavailable: ${state.engine.reason}",
                    style = hintStyle.copy(
                        color = OverlayPalette.TextError,
                        fontSize = 14.sp,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            state.engine is EngineState.Warming -> {
                Text(
                    text = "Starting…",
                    style = hintStyle,
                    maxLines = 1,
                    textAlign = TextAlign.Start,
                )
            }

            session is DictationState.Listening || session is DictationState.Armed -> {
                Text(
                    text = "Listening…",
                    style = hintStyle,
                    maxLines = 1,
                    textAlign = TextAlign.Start,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TokenStreamFlow(
    tokens: List<TranscriptToken>,
    committedStyle: TextStyle,
    liveTailStyle: TextStyle,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
) {
    val scrollState = rememberScrollState()

    LaunchedEffect(tokens.size, tokens.lastOrNull()?.text) {
        if (scrollState.maxValue > 0) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 118.dp)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                if (scrollState.value > 0) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.22f to Color.Black,
                            1f to Color.Black,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            .verticalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tokens.forEach { token ->
            key(token.id) {
                AnimatedTranscriptToken(
                    token = token,
                    style = if (token.isStable) committedStyle else liveTailStyle,
                    isReducedMotion = isReducedMotion,
                    animationTimeMsOverride = animationTimeMsOverride,
                )
            }
        }
    }
}

@Composable
private fun AnimatedTranscriptToken(
    token: TranscriptToken,
    style: TextStyle,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
) {
    val overrideProgress = animationTimeMsOverride?.let { nowMs ->
        if (isReducedMotion) {
            1f
        } else {
            val elapsed = (nowMs - token.enteredAtMs).coerceAtLeast(0L)
            val linear = (elapsed.toFloat() / TOKEN_FADE_DURATION_MS).coerceIn(0f, 1f)
            FastOutSlowInEasing.transform(linear)
        }
    }

    val progress = remember(token.id) {
        Animatable(if (isReducedMotion || overrideProgress != null) 1f else 0f)
    }

    LaunchedEffect(token.id, isReducedMotion, animationTimeMsOverride) {
        if (animationTimeMsOverride != null) return@LaunchedEffect
        if (isReducedMotion) {
            progress.snapTo(1f)
        } else if (progress.value < 1f) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = TOKEN_FADE_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }

    val effectiveProgress = overrideProgress ?: progress.value

    Text(
        text = token.text,
        style = style,
        modifier = Modifier.graphicsLayer {
            alpha = effectiveProgress
            translationY = (1f - effectiveProgress) * 6.dp.toPx()
        },
    )
}

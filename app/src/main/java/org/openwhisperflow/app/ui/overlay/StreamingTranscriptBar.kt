package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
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
    onBeginEdit: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
    onSubmitEdit: () -> Unit = {},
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
            state.isEditing -> {
                EditableTranscriptField(
                    text = state.editableText,
                    textStyle = committedStyle.copy(fontSize = 18.sp, lineHeight = 25.sp),
                    onValueChange = onDraftChanged,
                    onSubmit = onSubmitEdit,
                    autoFocus = animationTimeMsOverride == null,
                )
            }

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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onBeginEdit,
                        )
                        .semantics { contentDescription = "Tap to edit transcript" },
                ) {
                    TokenStreamFlow(
                        tokens = allTokens,
                        committedStyle = committedStyle,
                        liveTailStyle = liveTailStyle,
                        isReducedMotion = isReducedMotion,
                        animationTimeMsOverride = animationTimeMsOverride,
                    )
                    if (state.silence.shouldShowCue) {
                        Spacer(modifier = Modifier.size(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = OverlayPalette.EditHintText,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Tap to edit",
                                style = hintStyle.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = OverlayPalette.EditHintText,
                                ),
                            )
                        }
                    }
                }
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

@Composable
private fun EditableTranscriptField(
    text: String,
    textStyle: TextStyle,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    autoFocus: Boolean,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var fieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = text,
                selection = TextRange(text.length),
            ),
        )
    }

    LaunchedEffect(text) {
        if (fieldValue.text != text) {
            fieldValue = fieldValue.copy(
                text = text,
                selection = TextRange(text.length),
            )
        }
    }

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    val fieldShape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(fieldShape)
            .background(OverlayPalette.EditFieldFill)
            .border(BorderStroke(1.dp, OverlayPalette.EditFieldBorder), fieldShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = fieldValue,
            onValueChange = { updated ->
                fieldValue = updated
                if (updated.text != text) {
                    onValueChange(updated.text)
                }
            },
            textStyle = textStyle,
            cursorBrush = SolidColor(OverlayPalette.EditFieldCursor),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            maxLines = 5,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp, max = 140.dp)
                .focusRequester(focusRequester)
                .semantics { contentDescription = "Edit dictation text" },
            decorationBox = { innerTextField ->
                if (fieldValue.text.isEmpty()) {
                    Text(
                        text = "Type or edit message…",
                        style = textStyle.copy(
                            color = OverlayPalette.EditHintText,
                            fontWeight = FontWeight.Normal,
                        ),
                    )
                }
                innerTextField()
            },
        )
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

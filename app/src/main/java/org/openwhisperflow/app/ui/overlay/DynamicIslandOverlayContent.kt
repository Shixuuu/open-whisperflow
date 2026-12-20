package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.SilenceCountdown
import org.openwhisperflow.app.core.TranscriptToken

@Composable
fun DynamicIslandOverlayContent(
    state: OverlayUiState,
    audioMeter: AudioMeter = AudioMeter(),
    onSend: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
    onBeginEdit: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
) {
    val session = state.session
    val isBusy = session is DictationState.Finalizing || session is DictationState.Injecting
    val isSettling = session is DictationState.Settling
    val isSpeechActive = !state.isEditing && !isBusy && !isSettling && (
        audioMeter.isSpeechActive ||
            (session as? DictationState.Listening)?.isSpeechActive == true
        )
    val rmsNormalized = if (state.isEditing || isBusy || isSettling) {
        0f
    } else {
        audioMeter.rmsNormalized.coerceIn(0f, 1f)
    }

    val transcript = state.transcript
    val allTokens = remember(transcript.committedTokens, transcript.liveTailTokens) {
        transcript.committedTokens + transcript.liveTailTokens
    }
    val hasTranscript = allTokens.isNotEmpty()
    val showEditHint = !state.isEditing && !isBusy && !isSettling && hasTranscript

    val statusLabel = when {
        state.isEditing -> "Editing"
        isBusy -> "Sending"
        isSettling -> if (!session.message.isNullOrBlank()) "Done" else "Sent"
        state.engine is EngineState.Failed -> "Unavailable"
        state.engine is EngineState.Warming -> "Starting"
        else -> "Listening"
    }

    val rawCutoutTop = WindowInsets.displayCutout.asPaddingValues().calculateTopPadding()
    val cutoutHeight = if (rawCutoutTop > 0.dp) {
        rawCutoutTop.coerceIn(AstryxTokens.CutoutMinHeight, AstryxTokens.CutoutMaxHeight)
    } else {
        AstryxTokens.CutoutDefaultHeight
    }

    val entryProgress = remember(state.isReducedMotion, animationTimeMsOverride) {
        Animatable(if (state.isReducedMotion || animationTimeMsOverride != null) 1f else 0f)
    }
    LaunchedEffect(state.isReducedMotion, animationTimeMsOverride) {
        if (animationTimeMsOverride != null) return@LaunchedEffect
        if (state.isReducedMotion) {
            entryProgress.snapTo(1f)
        } else if (entryProgress.value < 1f) {
            entryProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = AstryxTokens.EnterDurationMs,
                    easing = AstryxTokens.StandardEasing,
                ),
            )
        }
    }

    val morphSpec = if (state.isReducedMotion || animationTimeMsOverride != null) {
        snap<androidx.compose.ui.unit.IntSize>()
    } else {
        tween(
            durationMillis = AstryxTokens.MorphDurationMs,
            easing = AstryxTokens.StandardEasing,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .padding(
                    top = AstryxTokens.OuterTopMargin,
                    start = AstryxTokens.OuterHorizontalPadding,
                    end = AstryxTokens.OuterHorizontalPadding,
                )
                .widthIn(max = AstryxTokens.MaxPillWidth)
                .fillMaxWidth()
                .graphicsLayer {
                    val p = entryProgress.value
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    scaleX = 0.42f + 0.58f * p
                    scaleY = 0.34f + 0.66f * p
                    alpha = (p * 1.4f).coerceIn(0f, 1f)
                }
                .shadow(
                    elevation = 16.dp,
                    shape = AstryxTokens.ExpandedPillShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.55f),
                    spotColor = Color.Black.copy(alpha = 0.65f),
                )
                .clip(AstryxTokens.ExpandedPillShape)
                .drawBehind {
                    val totalHeight = size.height.coerceAtLeast(1f)
                    val cutoutBand = cutoutHeight + AstryxTokens.PillTopPadding
                    val pureBlackEnd = (cutoutBand.toPx() / totalHeight).coerceIn(0f, 1f)
                    val blendEnd = ((cutoutBand + AstryxTokens.CutoutBlendDistance).toPx() / totalHeight)
                        .coerceIn(pureBlackEnd, 1f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to AstryxTokens.CutoutBlack,
                            pureBlackEnd to AstryxTokens.CutoutBlack,
                            blendEnd to AstryxTokens.PillCore,
                            1f to AstryxTokens.PillCore,
                        ),
                    )
                }
                .border(
                    BorderStroke(AstryxTokens.BorderWidth, AstryxTokens.HairlineBorder),
                    AstryxTokens.ExpandedPillShape,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .animateContentSize(animationSpec = morphSpec)
                .padding(
                    start = AstryxTokens.PillHorizontalPadding,
                    end = AstryxTokens.PillHorizontalPadding,
                    top = AstryxTokens.PillTopPadding,
                    bottom = AstryxTokens.PillBottomPadding,
                ),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IslandCutoutHeaderBar(
                    label = statusLabel,
                    cutoutHeight = cutoutHeight,
                    isEditing = state.isEditing,
                    isBusy = isBusy,
                    isSpeechActive = isSpeechActive,
                    rmsNormalized = rmsNormalized,
                    isReducedMotion = state.isReducedMotion,
                    animationTimeMsOverride = animationTimeMsOverride,
                )

                IslandTranscriptArea(
                    state = state,
                    allTokens = allTokens,
                    isReducedMotion = state.isReducedMotion,
                    animationTimeMsOverride = animationTimeMsOverride,
                    onBeginEdit = onBeginEdit,
                    onDraftChanged = onDraftChanged,
                    onSubmitEdit = onSend,
                )

                IslandControlRow(
                    canSend = state.canSend,
                    isBusy = isBusy,
                    isSettling = isSettling,
                    showEditHint = showEditHint,
                    silence = state.silence,
                    onSend = onSend,
                    onCancel = onCancel,
                    animationTimeMsOverride = animationTimeMsOverride,
                )
            }
        }
    }
}

@Composable
private fun IslandCutoutHeaderBar(
    label: String,
    cutoutHeight: Dp,
    isEditing: Boolean,
    isBusy: Boolean,
    isSpeechActive: Boolean,
    rmsNormalized: Float,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(cutoutHeight)
            .padding(horizontal = AstryxTokens.HeaderInsetPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            when {
                isBusy -> {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(AstryxTokens.AccentBlueSoft),
                    )
                }

                isEditing -> {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = AstryxTokens.AccentBlueSoft,
                        modifier = Modifier.size(13.dp),
                    )
                }

                else -> {
                    AstryxVoiceWaveform(
                        rmsNormalized = rmsNormalized,
                        isSpeechActive = isSpeechActive,
                        isReducedMotion = isReducedMotion,
                        animationTimeMsOverride = animationTimeMsOverride,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(AstryxTokens.CutoutCenterZoneWidth))

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = label,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                color = if (isSpeechActive || isBusy || isEditing) {
                    AstryxTokens.PrimaryText
                } else {
                    AstryxTokens.SecondaryText
                },
            )
        }
    }
}

@Composable
private fun AstryxVoiceWaveform(
    rmsNormalized: Float,
    isSpeechActive: Boolean,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
) {
    var liveTimeMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isReducedMotion, animationTimeMsOverride) {
        if (animationTimeMsOverride != null || isReducedMotion) return@LaunchedEffect
        while (true) {
            withFrameMillis { frameMs ->
                liveTimeMs = frameMs
            }
        }
    }

    val timeMs = animationTimeMsOverride ?: liveTimeMs
    val timeSec = timeMs / 1000f

    Canvas(
        modifier = Modifier
            .width(20.dp)
            .height(13.dp),
    ) {
        val barCount = 5
        val barWidth = 2.dp.toPx()
        val totalBarsWidth = barCount * barWidth
        val gap = (size.width - totalBarsWidth) / (barCount - 1)
        val centerY = size.height * 0.5f
        val minHeight = 3.dp.toPx()
        val maxHeight = size.height
        val baseWeights = floatArrayOf(0.46f, 0.78f, 1.0f, 0.82f, 0.50f)
        val phaseOffsets = floatArrayOf(0.0f, 1.1f, 2.2f, 3.3f, 4.4f)

        for (i in 0 until barCount) {
            val energy = if (isSpeechActive) {
                val wave = if (isReducedMotion) {
                    0.75f
                } else {
                    0.55f + 0.45f * sin(timeSec * 8.2f + phaseOffsets[i]).toFloat()
                }
                (0.28f + rmsNormalized * 0.72f * wave * baseWeights[i]).coerceIn(0.2f, 1f)
            } else {
                val idlePulse = if (isReducedMotion) {
                    0.5f
                } else {
                    0.5f + 0.5f * sin(timeSec * (2f * PI.toFloat() / 2.8f) + phaseOffsets[i] * 0.5f).toFloat()
                }
                (0.16f + idlePulse * 0.14f * baseWeights[i]).coerceIn(0.12f, 0.34f)
            }

            val barHeight = minHeight + (maxHeight - minHeight) * energy
            val color = when {
                !isSpeechActive -> AstryxTokens.WaveformIdle.copy(alpha = 0.85f)
                i == 2 -> AstryxTokens.PrimaryText
                i == 1 || i == 3 -> AstryxTokens.AccentBlueSoft
                else -> AstryxTokens.AccentBlue.copy(alpha = 0.85f)
            }

            drawRoundRect(
                color = color,
                topLeft = Offset(x = i * (barWidth + gap), y = centerY - barHeight * 0.5f),
                size = Size(width = barWidth, height = barHeight),
                cornerRadius = CornerRadius(barWidth * 0.5f, barWidth * 0.5f),
            )
        }
    }
}

@Composable
private fun IslandTranscriptArea(
    state: OverlayUiState,
    allTokens: List<TranscriptToken>,
    isReducedMotion: Boolean,
    animationTimeMsOverride: Long?,
    onBeginEdit: () -> Unit,
    onDraftChanged: (String) -> Unit,
    onSubmitEdit: () -> Unit,
) {
    val committedStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 16.sp,
            lineHeight = 23.sp,
            color = AstryxTokens.PrimaryText,
        )
    }
    val liveTailStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 23.sp,
            color = AstryxTokens.LiveTailText,
        )
    }
    val placeholderStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            color = AstryxTokens.SecondaryText,
        )
    }

    val session = state.session

    when {
        state.isEditing -> {
            IslandEditableField(
                text = state.editableText,
                textStyle = committedStyle,
                onValueChange = onDraftChanged,
                onSubmit = onSubmitEdit,
                autoFocus = animationTimeMsOverride == null,
            )
        }

        session is DictationState.Settling && !session.message.isNullOrBlank() -> {
            Text(
                text = session.message,
                style = committedStyle.copy(fontSize = 15.sp, lineHeight = 21.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        session is DictationState.Injecting && session.text.isNotBlank() -> {
            Text(
                text = session.text,
                style = committedStyle.copy(color = AstryxTokens.PrimaryText.copy(alpha = 0.85f)),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }

        allTokens.isNotEmpty() -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onBeginEdit,
                    )
                    .semantics { contentDescription = "Tap to edit transcript" },
            ) {
                IslandTokenFlow(
                    tokens = allTokens,
                    committedStyle = committedStyle,
                    liveTailStyle = liveTailStyle,
                    isReducedMotion = isReducedMotion,
                    animationTimeMsOverride = animationTimeMsOverride,
                )
            }
        }

        state.engine is EngineState.Failed -> {
            Text(
                text = "Model unavailable: ${state.engine.reason}",
                style = placeholderStyle.copy(
                    color = AstryxTokens.ErrorText,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        state.engine is EngineState.Warming -> {
            Text(
                text = "Preparing speech engine…",
                style = placeholderStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        session is DictationState.Listening || session is DictationState.Armed -> {
            Text(
                text = "Speak naturally…",
                style = placeholderStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (session is DictationState.Listening) {
                    Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onBeginEdit,
                        )
                        .semantics { contentDescription = "Tap to edit transcript" }
                } else {
                    Modifier
                },
            )
        }
    }
}

@Composable
private fun IslandEditableField(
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

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AstryxTokens.EditFieldShape)
            .background(AstryxTokens.ElevatedSurface)
            .border(
                BorderStroke(AstryxTokens.BorderWidth, AstryxTokens.HairlineBorder),
                AstryxTokens.EditFieldShape,
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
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
            cursorBrush = SolidColor(AstryxTokens.AccentBlueSoft),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp, max = 96.dp)
                .focusRequester(focusRequester)
                .semantics { contentDescription = "Edit dictation text" },
            decorationBox = { innerTextField ->
                if (fieldValue.text.isEmpty()) {
                    Text(
                        text = "Type or edit message…",
                        style = textStyle.copy(
                            color = AstryxTokens.SecondaryText,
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
private fun IslandTokenFlow(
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
            .heightIn(max = 96.dp)
            .then(
                if (scrollState.value > 0) {
                    Modifier
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.24f to Color.Black,
                                    1f to Color.Black,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                } else {
                    Modifier
                },
            )
            .verticalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tokens.forEach { token ->
            key(token.id) {
                IslandAnimatedToken(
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
private fun IslandAnimatedToken(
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
            val linear = (elapsed.toFloat() / AstryxTokens.TokenFadeDurationMs).coerceIn(0f, 1f)
            AstryxTokens.StandardEasing.transform(linear)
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
                    durationMillis = AstryxTokens.TokenFadeDurationMs,
                    easing = AstryxTokens.StandardEasing,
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
            translationY = (1f - effectiveProgress) * 4.dp.toPx()
        },
    )
}

@Composable
private fun IslandControlRow(
    canSend: Boolean,
    isBusy: Boolean,
    isSettling: Boolean,
    showEditHint: Boolean,
    silence: SilenceCountdown,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    animationTimeMsOverride: Long?,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.align(Alignment.CenterStart)) {
            IslandCancelButton(onClick = onCancel)
        }

        if (showEditHint) {
            Text(
                text = "Tap text to edit",
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                softWrap = false,
                color = AstryxTokens.SecondaryText,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
            if (!isSettling) {
                IslandSendPill(
                    canSend = canSend,
                    isBusy = isBusy,
                    silence = silence,
                    onClick = onSend,
                    animationTimeMsOverride = animationTimeMsOverride,
                )
            } else {
                Spacer(modifier = Modifier.size(36.dp))
            }
        }
    }
}

@Composable
private fun IslandCancelButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = "Cancel dictation" },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(AstryxTokens.ButtonShape)
                .background(AstryxTokens.ElevatedSurface)
                .border(
                    BorderStroke(AstryxTokens.BorderWidth, AstryxTokens.HairlineBorder),
                    AstryxTokens.ButtonShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = AstryxTokens.CancelIcon,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun IslandSendPill(
    canSend: Boolean,
    isBusy: Boolean,
    silence: SilenceCountdown,
    onClick: () -> Unit,
    animationTimeMsOverride: Long?,
) {
    val showCountdown = silence.shouldShowCue && canSend && !isBusy
    val isActive = canSend || isBusy
    val fillColor = if (isActive) AstryxTokens.SendActiveFill else AstryxTokens.SendDisabledFill
    val contentColor = if (isActive) AstryxTokens.PrimaryText else AstryxTokens.SecondaryText
    val border = if (!isActive) {
        BorderStroke(AstryxTokens.BorderWidth, AstryxTokens.HairlineBorder)
    } else {
        null
    }

    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
            .semantics {
                contentDescription = if (showCountdown) {
                    "Send dictation, auto-sending in ${silence.remainingSeconds} seconds"
                } else {
                    "Send dictation"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (showCountdown) {
            IslandCountdownRing(
                remainingFraction = silence.remainingFraction,
                modifier = Modifier.matchParentSize(),
            )
        }

        Surface(
            onClick = onClick,
            enabled = canSend && !isBusy,
            shape = AstryxTokens.ButtonShape,
            color = fillColor,
            contentColor = contentColor,
            border = border,
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
            modifier = Modifier
                .padding(if (showCountdown) 4.dp else 0.dp)
                .height(34.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (isBusy) {
                    if (animationTimeMsOverride != null) {
                        CircularProgressIndicator(
                            progress = { 0.72f },
                            modifier = Modifier.size(12.dp),
                            color = contentColor,
                            trackColor = contentColor.copy(alpha = 0.28f),
                            strokeWidth = 1.75.dp,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            color = contentColor,
                            strokeWidth = 1.75.dp,
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Sending",
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        color = contentColor,
                    )
                } else {
                    if (showCountdown) {
                        Text(
                            text = "${silence.remainingSeconds}s",
                            style = TextStyle(
                                fontFamily = FontFamily.SansSerif,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = AstryxTokens.CountdownBadgeText,
                                fontFeatureSettings = AstryxTokens.TabularNumbersFeature,
                            ),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }

                    Text(
                        text = "Send",
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = contentColor,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun IslandCountdownRing(
    remainingFraction: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokePx = 2.dp.toPx()
        val halfStroke = strokePx * 0.5f
        val left = halfStroke
        val top = halfStroke
        val right = size.width - halfStroke
        val bottom = size.height - halfStroke
        val radius = (bottom - top) * 0.5f

        val fullPath = Path().apply {
            val midX = (left + right) * 0.5f
            moveTo(midX, top)
            lineTo(right - radius, top)
            arcTo(
                rect = Rect(right - 2f * radius, top, right, bottom),
                startAngleDegrees = -90f,
                sweepAngleDegrees = 180f,
                forceMoveTo = false,
            )
            lineTo(left + radius, bottom)
            arcTo(
                rect = Rect(left, top, left + 2f * radius, bottom),
                startAngleDegrees = 90f,
                sweepAngleDegrees = 180f,
                forceMoveTo = false,
            )
            close()
        }

        drawPath(
            path = fullPath,
            color = AstryxTokens.CountdownTrack,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )

        val measure = PathMeasure()
        measure.setPath(fullPath, false)
        val totalLength = measure.length
        val clamped = remainingFraction.coerceIn(0f, 1f)
        if (clamped > 0.005f && totalLength > 0f) {
            val activePath = Path()
            val stopDist = totalLength * clamped
            measure.getSegment(0f, stopDist, activePath, startWithMoveTo = true)
            drawPath(
                path = activePath,
                color = AstryxTokens.CountdownArc,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            val tipPos = measure.getPosition(stopDist)
            if (tipPos != Offset.Unspecified) {
                drawCircle(
                    color = AstryxTokens.PrimaryText,
                    radius = strokePx * 0.6f,
                    center = tipPos,
                )
            }
        }
    }
}

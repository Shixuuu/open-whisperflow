package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.SilenceCountdown

@Composable
internal fun OverlayControlBar(
    state: OverlayUiState,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
) {
    val isBusy = state.session is DictationState.Finalizing || state.session is DictationState.Injecting
    val isSettling = state.session is DictationState.Settling

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CancelCircleButton(onClick = onCancel)

        if (!isSettling) {
            SendPillButton(
                canSend = state.canSend,
                isBusy = isBusy,
                silence = state.silence,
                onClick = onSend,
                animationTimeMsOverride = animationTimeMsOverride,
            )
        } else {
            Spacer(modifier = Modifier.size(48.dp))
        }
    }
}

@Composable
private fun CancelCircleButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = "Cancel dictation" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(OverlayPalette.CancelFill)
                .border(BorderStroke(1.dp, OverlayPalette.CancelBorder), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = OverlayPalette.CancelIcon,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SendPillButton(
    canSend: Boolean,
    isBusy: Boolean,
    silence: SilenceCountdown,
    onClick: () -> Unit,
    animationTimeMsOverride: Long? = null,
) {
    val showCountdown = silence.shouldShowCue && canSend && !isBusy
    val pillShape = RoundedCornerShape(9999.dp)
    val fillColor = if (canSend || isBusy) OverlayPalette.SendActiveFill else OverlayPalette.SendIdleFill
    val borderColor = if (canSend || isBusy) OverlayPalette.SendActiveBorder else OverlayPalette.SendIdleBorder
    val contentColor = if (canSend || isBusy) OverlayPalette.SendActiveContent else OverlayPalette.SendIdleContent

    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
            PillCountdownRing(
                remainingFraction = silence.remainingFraction,
                modifier = Modifier.matchParentSize(),
            )
        }

        Surface(
            onClick = onClick,
            enabled = canSend && !isBusy,
            shape = pillShape,
            color = fillColor,
            contentColor = contentColor,
            border = if (showCountdown) null else BorderStroke(1.dp, borderColor),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
            modifier = Modifier
                .padding(3.dp)
                .height(40.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (isBusy) {
                    if (animationTimeMsOverride != null) {
                        CircularProgressIndicator(
                            progress = { 0.72f },
                            modifier = Modifier.size(14.dp),
                            color = contentColor,
                            trackColor = contentColor.copy(alpha = 0.25f),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = contentColor,
                            strokeWidth = 2.dp,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Sending",
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        color = contentColor,
                    )
                } else {
                    AnimatedVisibility(
                        visible = showCountdown,
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${silence.remainingSeconds}s",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = OverlayPalette.CountdownBadgeText,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                    }

                    Text(
                        text = "Send",
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = contentColor,
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Icon(
                        imageVector = Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PillCountdownRing(
    remainingFraction: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokePx = 2.5.dp.toPx()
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
            color = OverlayPalette.CountdownTrack,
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
                color = OverlayPalette.CountdownArc,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            val tipPos = measure.getPosition(stopDist)
            if (tipPos != Offset.Unspecified) {
                drawCircle(
                    color = OverlayPalette.WaveShimmerTip.copy(alpha = 0.40f),
                    radius = strokePx * 1.9f,
                    center = tipPos,
                )
                drawCircle(
                    color = Color.White,
                    radius = strokePx * 0.65f,
                    center = tipPos,
                )
            }
        }
    }
}

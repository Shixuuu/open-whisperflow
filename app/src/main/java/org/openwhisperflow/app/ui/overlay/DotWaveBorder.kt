package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal data class PerimeterPoint(
    val x: Float,
    val y: Float,
    val nx: Float,
    val ny: Float,
    val u: Float,
)

internal data class DotSample(
    val intensity: Float,
    val radiusPx: Float,
    val alpha: Float,
    val color: Color,
    val drawGlow: Boolean,
)

enum class WaveBorderMode {
    IDLE,
    LISTENING,
    SPEAKING,
    FINALIZING,
    SETTLING,
}

internal fun computeWaveHeight(u: Float, phase: Float): Float {
    val twoPi = (2.0 * PI).toFloat()
    val primary = sin(twoPi * (u * 3f - phase))
    val secondary = sin(twoPi * (u * 7f + phase * 1.4f))
    val ripple = sin(twoPi * (u * 13f - phase * 2.1f))
    val raw = 0.56f * primary + 0.30f * secondary + 0.14f * ripple
    return ((raw + 1f) * 0.5f).coerceIn(0f, 1f)
}

internal fun colorForIntensity(intensity: Float): Color {
    val t = intensity.coerceIn(0f, 1f)
    return when {
        t < 0.28f -> lerp(OverlayPalette.WaveDeepEdge, OverlayPalette.WaveCore, t / 0.28f)
        t < 0.58f -> lerp(OverlayPalette.WaveCore, OverlayPalette.WaveBrightCrest, (t - 0.28f) / 0.30f)
        t < 0.84f -> lerp(OverlayPalette.WaveBrightCrest, OverlayPalette.WavePeakGlow, (t - 0.58f) / 0.26f)
        else -> lerp(OverlayPalette.WavePeakGlow, OverlayPalette.WaveShimmerTip, (t - 0.84f) / 0.16f)
    }
}

internal fun computeDotSample(
    rowIndex: Int,
    rowCount: Int,
    waveHeight: Float,
    amplitude: Float,
    minRadiusPx: Float,
    maxRadiusPx: Float,
    globalAlphaScale: Float = 1f,
): DotSample? {
    val rowRatio = if (rowCount <= 1) 0f else rowIndex.toFloat() / (rowCount - 1).toFloat()
    val reach = (0.34f + amplitude * 0.86f) * (0.48f + 0.72f * waveHeight)
    val depthSignal = (reach - rowRatio * 0.85f).coerceIn(0f, 1f)
    if (depthSignal < 0.08f) return null

    val falloff = (1f - rowRatio * 0.54f).coerceIn(0.30f, 1f)
    val shaped = depthSignal.pow(0.82f)
    val intensity = (shaped * (0.42f + 0.44f * waveHeight) + amplitude * 0.22f)
        .coerceIn(0f, 1f)
    val alpha = ((0.24f + 0.74f * shaped * falloff) * globalAlphaScale).coerceIn(0f, 0.96f)
    if (alpha < 0.06f) return null

    val radiusPx = minRadiusPx + (maxRadiusPx - minRadiusPx) *
        (0.30f + 0.70f * shaped) * (0.74f + 0.26f * amplitude)
    return DotSample(
        intensity = intensity,
        radiusPx = radiusPx,
        alpha = alpha,
        color = colorForIntensity(intensity),
        drawGlow = intensity > 0.78f && rowIndex == 0 && globalAlphaScale > 0.4f,
    )
}

internal fun buildRoundedRectPerimeter(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    cornerRadius: Float,
    spacingPx: Float,
): List<PerimeterPoint> {
    val width = (right - left).coerceAtLeast(1f)
    val height = (bottom - top).coerceAtLeast(1f)
    val r = cornerRadius.coerceIn(0f, min(width, height) * 0.5f)
    val topLen = (width - 2f * r).coerceAtLeast(0f)
    val sideLen = (height - 2f * r).coerceAtLeast(0f)
    val arcLen = (0.5 * PI * r).toFloat()
    val totalLen = 2f * topLen + 2f * sideLen + 4f * arcLen
    if (totalLen <= 1f || spacingPx <= 0.5f) return emptyList()

    val count = (totalLen / spacingPx).toInt().coerceAtLeast(24)
    val points = ArrayList<PerimeterPoint>(count)
    val step = totalLen / count.toFloat()

    for (i in 0 until count) {
        var d = i * step
        val u = i.toFloat() / count.toFloat()

        val pt = when {
            d < topLen -> PerimeterPoint(left + r + d, top, 0f, 1f, u)
            else -> {
                d -= topLen
                if (d < arcLen && r > 0f) {
                    val a = (-PI * 0.5).toFloat() + d / r
                    val cx = right - r
                    val cy = top + r
                    PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), u)
                } else {
                    d -= arcLen
                    if (d < sideLen) {
                        PerimeterPoint(right, top + r + d, -1f, 0f, u)
                    } else {
                        d -= sideLen
                        if (d < arcLen && r > 0f) {
                            val a = d / r
                            val cx = right - r
                            val cy = bottom - r
                            PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), u)
                        } else {
                            d -= arcLen
                            if (d < topLen) {
                                PerimeterPoint(right - r - d, bottom, 0f, -1f, u)
                            } else {
                                d -= topLen
                                if (d < arcLen && r > 0f) {
                                    val a = (PI * 0.5).toFloat() + d / r
                                    val cx = left + r
                                    val cy = bottom - r
                                    PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), u)
                                } else {
                                    d -= arcLen
                                    if (d < sideLen) {
                                        PerimeterPoint(left, bottom - r - d, 1f, 0f, u)
                                    } else {
                                        d -= sideLen
                                        val a = PI.toFloat() + if (r > 0f) d / r else 0f
                                        val cx = left + r
                                        val cy = top + r
                                        PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), u)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        points.add(pt)
    }
    return points
}

@Composable
fun DotWaveBorder(
    rmsNormalized: Float,
    isSpeechActive: Boolean,
    mode: WaveBorderMode,
    isReducedMotion: Boolean,
    modifier: Modifier = Modifier,
    animationTimeMsOverride: Long? = null,
    edgeInset: Dp = 5.dp,
    cornerRadius: Dp = 32.dp,
) {
    var liveTimeSec by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(animationTimeMsOverride, isReducedMotion) {
        if (animationTimeMsOverride != null || isReducedMotion) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { nowNanos ->
                liveTimeSec = ((nowNanos - startNanos) / 1_000_000_000.0).toFloat()
            }
        }
    }

    val targetAmplitude = when (mode) {
        WaveBorderMode.IDLE -> 0.14f
        WaveBorderMode.LISTENING -> if (isSpeechActive) {
            (0.45f + rmsNormalized * 0.55f).coerceIn(0.45f, 1f)
        } else {
            (0.18f + rmsNormalized * 0.65f).coerceIn(0.18f, 0.72f)
        }
        WaveBorderMode.SPEAKING -> (0.58f + rmsNormalized * 0.42f).coerceIn(0.58f, 1f)
        WaveBorderMode.FINALIZING -> 0.34f
        WaveBorderMode.SETTLING -> 0.16f
    }

    val animatedAmplitude by animateFloatAsState(
        targetValue = targetAmplitude,
        animationSpec = tween(durationMillis = if (isSpeechActive) 90 else 240),
        label = "dotWaveAmplitude",
    )

    val effectiveTimeSec = if (animationTimeMsOverride != null) {
        animationTimeMsOverride / 1000f
    } else {
        liveTimeSec
    }

    val effectiveAmplitude = if (animationTimeMsOverride != null) {
        targetAmplitude
    } else {
        animatedAmplitude
    }

    val globalAlphaScale = when (mode) {
        WaveBorderMode.SETTLING -> 0.45f
        WaveBorderMode.FINALIZING -> 0.78f
        else -> 1f
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val insetPx = edgeInset.toPx()
        val spacingPx = 7.8.dp.toPx()
        val rowPitchPx = 7.0.dp.toPx()
        val minRadiusPx = 1.15.dp.toPx()
        val maxRadiusPx = 3.1.dp.toPx()
        val cornerPx = cornerRadius.toPx()

        val perimeter = buildRoundedRectPerimeter(
            left = insetPx,
            top = insetPx,
            right = size.width - insetPx,
            bottom = size.height - insetPx,
            cornerRadius = cornerPx,
            spacingPx = spacingPx,
        )

        val breath = if (isReducedMotion) {
            0.5f
        } else {
            (sin(effectiveTimeSec * 2.1f) * 0.5f + 0.5f)
        }

        val phase = if (isReducedMotion) {
            0.12f
        } else {
            val speed = when (mode) {
                WaveBorderMode.SPEAKING -> 0.62f
                WaveBorderMode.FINALIZING -> 0.90f
                else -> 0.24f + effectiveAmplitude * 0.34f
            }
            (effectiveTimeSec * speed) % 1f
        }

        val speechWaveMod = if (isReducedMotion) {
            effectiveAmplitude
        } else {
            (effectiveAmplitude * (0.90f + 0.14f * breath)).coerceIn(0.12f, 1f)
        }

        val rowCount = when {
            isReducedMotion -> 3
            speechWaveMod > 0.50f -> 5
            speechWaveMod > 0.28f -> 4
            else -> 3
        }

        for (row in 0 until rowCount) {
            val stagger = if (row % 2 == 1) 0.5f / perimeter.size.coerceAtLeast(1) else 0f
            val baseOffset = row * rowPitchPx

            for (idx in perimeter.indices) {
                if (row % 2 == 1 && idx % 2 == 0 && row >= 3) continue
                val pt = perimeter[idx]
                val u = (pt.u + stagger) % 1f
                val waveHeight = if (isReducedMotion) {
                    0.42f + 0.12f * sin((u * 2f * PI).toFloat() * 4f)
                } else {
                    computeWaveHeight(u, phase)
                }

                val sample = computeDotSample(
                    rowIndex = row,
                    rowCount = rowCount,
                    waveHeight = waveHeight,
                    amplitude = speechWaveMod,
                    minRadiusPx = minRadiusPx,
                    maxRadiusPx = maxRadiusPx,
                    globalAlphaScale = globalAlphaScale,
                ) ?: continue

                val waveDisplacement = if (isReducedMotion) {
                    0f
                } else {
                    waveHeight * speechWaveMod * (2.5.dp.toPx() + row * 1.4.dp.toPx())
                }
                val inward = baseOffset + waveDisplacement
                val cx = pt.x + pt.nx * inward
                val cy = pt.y + pt.ny * inward

                val edgeGuard = abs(pt.nx) + abs(pt.ny)
                if (edgeGuard <= 0.1f) continue

                if (sample.drawGlow) {
                    drawCircle(
                        color = sample.color.copy(alpha = sample.alpha * 0.22f),
                        radius = sample.radiusPx * 1.95f,
                        center = Offset(cx, cy),
                    )
                }

                drawCircle(
                    color = sample.color.copy(alpha = sample.alpha),
                    radius = sample.radiusPx,
                    center = Offset(cx, cy),
                )
            }
        }
    }
}

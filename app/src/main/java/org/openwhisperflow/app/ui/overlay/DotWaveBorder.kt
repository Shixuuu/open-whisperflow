package org.openwhisperflow.app.ui.overlay

import android.graphics.Paint
import android.graphics.Typeface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal val ASCII_DENSITY_RAMP = charArrayOf(
    '-',
    '=',
    '+',
    '*',
    '#',
    '%',
)

internal data class PerimeterPoint(
    val x: Float,
    val y: Float,
    val nx: Float,
    val ny: Float,
    val u: Float,
)

internal data class AsciiCellSample(
    val glyph: Char,
    val intensity: Float,
    val alpha: Float,
    val color: Color,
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
    val secondary = sin(twoPi * (u * 6f + phase * 1.35f))
    val ripple = sin(twoPi * (u * 10f - phase * 1.9f))
    val raw = 0.60f * primary + 0.28f * secondary + 0.12f * ripple
    return ((raw + 1f) * 0.5f).coerceIn(0f, 1f)
}

internal fun colorForIntensity(intensity: Float): Color {
    val t = intensity.coerceIn(0f, 1f)
    return when {
        t < 0.30f -> lerp(OverlayPalette.WaveDeepEdge, OverlayPalette.WaveCore, t / 0.30f)
        t < 0.62f -> lerp(OverlayPalette.WaveCore, OverlayPalette.WaveBrightCrest, (t - 0.30f) / 0.32f)
        t < 0.86f -> lerp(OverlayPalette.WaveBrightCrest, OverlayPalette.WavePeakGlow, (t - 0.62f) / 0.24f)
        else -> lerp(OverlayPalette.WavePeakGlow, OverlayPalette.WaveShimmerTip, (t - 0.86f) / 0.14f)
    }
}

internal fun glyphForDensity(density: Float, ramp: CharArray = ASCII_DENSITY_RAMP): Char {
    if (ramp.isEmpty()) return ' '
    val clamped = density.coerceIn(0f, 0.9999f)
    val index = (clamped * ramp.size).toInt().coerceIn(0, ramp.lastIndex)
    return ramp[index]
}

/**
 * Computes inward distance from a rounded rectangle occupying [0, width] x [0, height].
 * Zero at the rounded edge, positive toward the screen center, negative outside rounded corners.
 */
internal fun roundedRectInwardDistance(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    cornerRadius: Float,
): Float {
    val halfW = width * 0.5f
    val halfH = height * 0.5f
    val r = cornerRadius.coerceIn(0f, min(halfW, halfH))
    val qx = abs(x - halfW) - (halfW - r)
    val qy = abs(y - halfH) - (halfH - r)
    val outside = hypot(max(qx, 0f), max(qy, 0f))
    val inside = min(max(qx, qy), 0f)
    val signedDist = outside + inside - r
    return -signedDist
}

/**
 * Continuous seam-free perimeter coordinate u in [0, 1) around a screen rectangle.
 * Uses aspect-scaled arc length so wave crests have uniform physical wavelength on all 4 edges.
 */
internal fun perimeterCoordU(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
): Float {
    val safeW = width.coerceAtLeast(1f)
    val safeH = height.coerceAtLeast(1f)
    val distTop = y
    val distBottom = safeH - y
    val distLeft = x
    val distRight = safeW - x
    val minDist = min(min(distTop, distBottom), min(distLeft, distRight))
    val totalPerimeter = 2f * (safeW + safeH)

    val s = when (minDist) {
        distTop -> x.coerceIn(0f, safeW)
        distRight -> safeW + y.coerceIn(0f, safeH)
        distBottom -> safeW + safeH + (safeW - x).coerceIn(0f, safeW)
        else -> 2f * safeW + safeH + (safeH - y).coerceIn(0f, safeH)
    }
    return (s / totalPerimeter).coerceIn(0f, 0.99999f)
}

internal fun computeWaveReachPx(
    baseDepthPx: Float,
    dynamicDepthPx: Float,
    waveHeight: Float,
    amplitude: Float,
): Float {
    val amp = amplitude.coerceIn(0f, 1f)
    val wh = waveHeight.coerceIn(0f, 1f)
    val shapedWave = wh.pow(1.18f)
    return baseDepthPx + dynamicDepthPx * (0.28f + 0.72f * amp) * (0.14f + 0.86f * shapedWave)
}

internal fun computeAsciiCellSample(
    inwardDistPx: Float,
    waveReachPx: Float,
    waveHeight: Float,
    amplitude: Float,
    globalAlphaScale: Float = 1f,
    ramp: CharArray = ASCII_DENSITY_RAMP,
): AsciiCellSample? {
    if (waveReachPx <= 0.5f || inwardDistPx > waveReachPx) return null

    val clampedDist = inwardDistPx.coerceAtLeast(0f)
    val t = (clampedDist / waveReachPx).coerceIn(0f, 1f) // 0 = outer edge, 1 = inner crest
    val edgeStrength = (1f - t).pow(1.15f)
    if (edgeStrength < 0.06f) return null

    val amp = amplitude.coerceIn(0f, 1f)
    val density = (edgeStrength * (0.78f + 0.22f * amp) + (1f - t) * waveHeight * 0.14f)
        .coerceIn(0f, 1f)
    val intensity = (edgeStrength * 0.66f + waveHeight * 0.20f + amp * 0.14f)
        .coerceIn(0f, 1f)
    val alpha = (edgeStrength * (0.44f + 0.48f * amp) * globalAlphaScale)
        .coerceIn(0f, 0.92f)
    if (alpha < 0.05f) return null

    // Deep crisp electric blue right at edge -> luminous soft ice-blue toward the crest.
    val edgeColor = lerp(
        OverlayPalette.WaveIceHighlight,
        colorForIntensity(1f - intensity * 0.82f),
        (0.28f + 0.72f * edgeStrength).coerceIn(0f, 1f),
    )
    return AsciiCellSample(
        glyph = glyphForDensity(density, ramp),
        intensity = intensity,
        alpha = alpha,
        color = edgeColor,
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
    edgeInset: Dp = 0.dp,
    cornerRadius: Dp = 26.dp,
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
            (0.46f + rmsNormalized * 0.54f).coerceIn(0.46f, 1f)
        } else {
            (0.18f + rmsNormalized * 0.62f).coerceIn(0.18f, 0.72f)
        }
        WaveBorderMode.SPEAKING -> (0.62f + rmsNormalized * 0.38f).coerceIn(0.62f, 1f)
        WaveBorderMode.FINALIZING -> 0.36f
        WaveBorderMode.SETTLING -> 0.16f
    }

    val animatedAmplitude by animateFloatAsState(
        targetValue = targetAmplitude,
        animationSpec = tween(durationMillis = if (isSpeechActive) 90 else 240),
        label = "asciiWaveAmplitude",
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
        WaveBorderMode.SETTLING -> 0.44f
        WaveBorderMode.FINALIZING -> 0.78f
        WaveBorderMode.IDLE -> 0.72f
        else -> 1f
    }

    val glyphPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            isSubpixelText = true
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        val insetPx = edgeInset.toPx()
        val cornerPx = cornerRadius.toPx()
        val baseDepthPx = when (mode) {
            WaveBorderMode.SPEAKING -> 10.dp.toPx()
            WaveBorderMode.FINALIZING -> 8.dp.toPx()
            WaveBorderMode.SETTLING -> 5.dp.toPx()
            else -> 6.dp.toPx()
        }
        val dynamicDepthPx = when (mode) {
            WaveBorderMode.SPEAKING -> 40.dp.toPx()
            WaveBorderMode.FINALIZING -> 16.dp.toPx()
            WaveBorderMode.SETTLING -> 8.dp.toPx()
            else -> 18.dp.toPx()
        }

        val breath = if (isReducedMotion) {
            0.5f
        } else {
            sin(effectiveTimeSec * 2.0f) * 0.5f + 0.5f
        }

        val phase = if (isReducedMotion) {
            0.12f
        } else {
            val speed = when (mode) {
                WaveBorderMode.SPEAKING -> 0.54f
                WaveBorderMode.FINALIZING -> 0.78f
                else -> 0.22f + effectiveAmplitude * 0.30f
            }
            (effectiveTimeSec * speed) % 1f
        }

        val waveAmp = if (isReducedMotion) {
            effectiveAmplitude
        } else {
            (effectiveAmplitude * (0.90f + 0.14f * breath)).coerceIn(0.12f, 1f)
        }

        // Layer 1: Silky continuous transparent blue gradient wash hugging all 4 edges.
        // Extends softly beyond the ASCII wave crest (1.32x) so glyphs dissolve effortlessly
        // into translucent electric blue with ZERO corner seams or empty gaps.
        val perimeter = buildRoundedRectPerimeter(
            left = insetPx,
            top = insetPx,
            right = w - insetPx,
            bottom = h - insetPx,
            cornerRadius = cornerPx,
            spacingPx = 10.dp.toPx(),
        )
        if (perimeter.isEmpty()) return@Canvas

        val waveReachPerPt = FloatArray(perimeter.size) { i ->
            val u = perimeter[i].u
            val wh = if (isReducedMotion) {
                0.42f + 0.12f * sin((u * 2f * PI).toFloat() * 4f)
            } else {
                computeWaveHeight(u, phase)
            }
            computeWaveReachPx(baseDepthPx, dynamicDepthPx, wh, waveAmp) * 1.32f
        }

        val gradientSteps = 22
        val peakEdgeAlpha = ((0.38f + 0.34f * waveAmp) * globalAlphaScale).coerceIn(0.16f, 0.74f)
        val ringPath = Path()
        var prevAlpha = 0f

        for (step in gradientSteps downTo 1) {
            val depthFrac = step.toFloat() / gradientSteps.toFloat()
            val normalizedEdgeProximity = (1f - depthFrac).coerceIn(0f, 1f)
            val targetAlpha = peakEdgeAlpha * normalizedEdgeProximity.pow(1.55f)
            val stepAlpha = ((targetAlpha - prevAlpha) / (1f - prevAlpha)).coerceIn(0f, 1f)
            prevAlpha = targetAlpha
            if (stepAlpha < 0.002f) continue

            val bandColor = when {
                normalizedEdgeProximity > 0.70f -> lerp(
                    OverlayPalette.WaveCore,
                    OverlayPalette.WaveDeepEdge,
                    (normalizedEdgeProximity - 0.70f) / 0.30f,
                )
                normalizedEdgeProximity > 0.36f -> lerp(
                    OverlayPalette.WaveBrightCrest,
                    OverlayPalette.WaveCore,
                    (normalizedEdgeProximity - 0.36f) / 0.34f,
                )
                else -> lerp(
                    OverlayPalette.WavePeakGlow,
                    OverlayPalette.WaveBrightCrest,
                    normalizedEdgeProximity / 0.36f,
                )
            }

            ringPath.reset()
            ringPath.fillType = PathFillType.EvenOdd
            ringPath.moveTo(0f, 0f)
            ringPath.lineTo(w, 0f)
            ringPath.lineTo(w, h)
            ringPath.lineTo(0f, h)
            ringPath.close()

            for (i in perimeter.indices) {
                val pt = perimeter[i]
                val reach = waveReachPerPt[i] * depthFrac
                val ix = (pt.x + pt.nx * reach).coerceIn(0f, w)
                val iy = (pt.y + pt.ny * reach).coerceIn(0f, h)
                if (i == 0) {
                    ringPath.moveTo(ix, iy)
                } else {
                    ringPath.lineTo(ix, iy)
                }
            }
            ringPath.close()

            drawPath(
                path = ringPath,
                color = bandColor.copy(alpha = stepAlpha),
            )
        }

        // Layer 2: Tight, crisp monospace ASCII density-ramp wave integrated inside the gradient.
        // Cells sit directly inside the continuous blue wash so there are zero ugly empty gaps
        // while keeping the pure ASCII character rhythm sharp and minimal.
        val cellW = 5.4.dp.toPx()
        val cellH = 6.8.dp.toPx()
        glyphPaint.textSize = 7.6.dp.toPx()
        val fontMetrics = glyphPaint.fontMetrics
        val baselineOffset = -(fontMetrics.ascent + fontMetrics.descent) * 0.5f

        val maxPossibleReach = baseDepthPx + dynamicDepthPx + cellH
        val cols = (w / cellW).toInt() + 1
        val rows = (h / cellH).toInt() + 1
        val edgeCols = (maxPossibleReach / cellW).toInt() + 1
        val edgeRows = (maxPossibleReach / cellH).toInt() + 1
        val charBuf = CharArray(1)

        drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            for (row in 0 until rows) {
                val cy = (row + 0.5f) * cellH
                val nearTopOrBottom = row < edgeRows || row >= rows - edgeRows

                for (col in 0 until cols) {
                    if (!nearTopOrBottom && col >= edgeCols && col < cols - edgeCols) continue
                    val cx = (col + 0.5f) * cellW

                    val inwardDist = roundedRectInwardDistance(
                        x = cx,
                        y = cy,
                        width = w,
                        height = h,
                        cornerRadius = cornerPx,
                    )
                    if (inwardDist > maxPossibleReach) continue

                    val u = perimeterCoordU(cx, cy, w, h)
                    val waveHeight = if (isReducedMotion) {
                        0.42f + 0.12f * sin((u * 2f * PI).toFloat() * 4f)
                    } else {
                        computeWaveHeight(u, phase)
                    }
                    val reachPx = computeWaveReachPx(baseDepthPx, dynamicDepthPx, waveHeight, waveAmp)
                    val sample = computeAsciiCellSample(
                        inwardDistPx = inwardDist,
                        waveReachPx = reachPx,
                        waveHeight = waveHeight,
                        amplitude = waveAmp,
                        globalAlphaScale = globalAlphaScale,
                    ) ?: continue

                    glyphPaint.color = sample.color.copy(alpha = sample.alpha).toArgb()
                    charBuf[0] = sample.glyph
                    nativeCanvas.drawText(charBuf, 0, 1, cx, cy + baselineOffset, glyphPaint)
                }
            }
        }
    }
}

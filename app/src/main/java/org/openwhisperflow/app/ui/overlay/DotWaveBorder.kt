package org.openwhisperflow.app.ui.overlay

import android.graphics.Matrix
import android.graphics.SweepGradient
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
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

internal data class LiquidParticleSample(
    val x: Float,
    val y: Float,
    val coreRadiusPx: Float,
    val haloRadiusPx: Float,
    val alpha: Float,
    val color: Color,
)

internal data class ParticleSeed(
    val baseU: Float,
    val driftSpeed: Float,
    val floatSpeed: Float,
    val phaseOffset: Float,
    val reachFactor: Float,
    val sizeFactor: Float,
    val lateralSway: Float,
    val tintT: Float,
)

enum class WaveBorderMode {
    IDLE,
    LISTENING,
    SPEAKING,
    FINALIZING,
    SETTLING,
}

private val PARTICLE_SEEDS: List<ParticleSeed> = List(32) { idx ->
    val f1 = fract(sin((idx + 1) * 12.9898f) * 43758.547f)
    val f2 = fract(sin((idx + 1) * 78.233f) * 24634.635f)
    val f3 = fract(sin((idx + 1) * 39.425f) * 19283.47f)
    val f4 = fract(sin((idx + 1) * 93.117f) * 31415.926f)
    ParticleSeed(
        baseU = (idx.toFloat() / 32f + f1 * 0.025f) % 1f,
        driftSpeed = (if (idx % 2 == 0) 1f else -1f) * (0.012f + f2 * 0.022f),
        floatSpeed = 0.24f + f3 * 0.28f,
        phaseOffset = f4,
        reachFactor = 0.36f + f1 * 0.72f,
        sizeFactor = 0.70f + f2 * 0.75f,
        lateralSway = 0.004f + f3 * 0.010f,
        tintT = f4,
    )
}

private fun fract(value: Float): Float = value - floor(value)

internal fun computeWaveHeight(u: Float, phase: Float): Float {
    val twoPi = (2.0 * PI).toFloat()
    val primary = sin(twoPi * (u * 2f - phase))
    val secondary = sin(twoPi * (u * 5f + phase * 1.25f))
    val ripple = sin(twoPi * (u * 8f - phase * 1.7f))
    val raw = 0.56f * primary + 0.30f * secondary + 0.14f * ripple
    return ((raw + 1f) * 0.5f).coerceIn(0f, 1f)
}

internal fun auroraColorAt(u: Float, phase: Float): Color {
    val twoPi = (2.0 * PI).toFloat()
    val wave = (sin(twoPi * (u * 2f - phase * 0.85f)) * 0.5f + 0.5f).coerceIn(0f, 1f)
    val accent = (sin(twoPi * (u * 3f + phase * 1.15f + 0.3f)) * 0.5f + 0.5f).coerceIn(0f, 1f)
    val base = when {
        wave < 0.34f -> lerp(OverlayPalette.WaveDeepEdge, OverlayPalette.WaveCore, wave / 0.34f)
        wave < 0.68f -> lerp(OverlayPalette.WaveCore, OverlayPalette.WaveBrightCrest, (wave - 0.34f) / 0.34f)
        else -> lerp(OverlayPalette.WaveBrightCrest, OverlayPalette.WavePeakGlow, (wave - 0.68f) / 0.32f)
    }
    return lerp(base, OverlayPalette.WaveCyanAccent, accent * 0.24f)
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

internal fun computeWaveReachPx(
    baseDepthPx: Float,
    dynamicDepthPx: Float,
    waveHeight: Float,
    amplitude: Float,
): Float {
    val amp = amplitude.coerceIn(0f, 1f)
    val wh = waveHeight.coerceIn(0f, 1f)
    val smoothWave = wh.pow(1.12f)
    return baseDepthPx + dynamicDepthPx * (0.28f + 0.72f * amp) * (0.22f + 0.78f * smoothWave)
}

internal fun samplePerimeterPoint(
    u: Float,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    cornerRadius: Float,
): PerimeterPoint {
    val normU = fract(u)
    val width = (right - left).coerceAtLeast(1f)
    val height = (bottom - top).coerceAtLeast(1f)
    val r = cornerRadius.coerceIn(0f, min(width, height) * 0.5f)
    val topLen = (width - 2f * r).coerceAtLeast(0f)
    val sideLen = (height - 2f * r).coerceAtLeast(0f)
    val arcLen = (0.5 * PI * r).toFloat()
    val totalLen = (2f * topLen + 2f * sideLen + 4f * arcLen).coerceAtLeast(1f)

    var d = normU * totalLen
    return when {
        d < topLen -> PerimeterPoint(left + r + d, top, 0f, 1f, normU)
        else -> {
            d -= topLen
            if (d < arcLen && r > 0f) {
                val a = (-PI * 0.5).toFloat() + d / r
                val cx = right - r
                val cy = top + r
                PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), normU)
            } else {
                d -= arcLen
                if (d < sideLen) {
                    PerimeterPoint(right, top + r + d, -1f, 0f, normU)
                } else {
                    d -= sideLen
                    if (d < arcLen && r > 0f) {
                        val a = d / r
                        val cx = right - r
                        val cy = bottom - r
                        PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), normU)
                    } else {
                        d -= arcLen
                        if (d < topLen) {
                            PerimeterPoint(right - r - d, bottom, 0f, -1f, normU)
                        } else {
                            d -= topLen
                            if (d < arcLen && r > 0f) {
                                val a = (PI * 0.5).toFloat() + d / r
                                val cx = left + r
                                val cy = bottom - r
                                PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), normU)
                            } else {
                                d -= arcLen
                                if (d < sideLen) {
                                    PerimeterPoint(left, bottom - r - d, 1f, 0f, normU)
                                } else {
                                    d -= sideLen
                                    val a = PI.toFloat() + if (r > 0f) d / r else 0f
                                    val cx = left + r
                                    val cy = top + r
                                    PerimeterPoint(cx + r * cos(a), cy + r * sin(a), -cos(a), -sin(a), normU)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun computeParticleSample(
    seed: ParticleSeed,
    timeSec: Float,
    amplitude: Float,
    globalAlphaScale: Float,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    cornerRadius: Float,
    minInwardPx: Float,
    maxInwardPx: Float,
    baseCoreRadiusPx: Float,
): LiquidParticleSample? {
    val amp = amplitude.coerceIn(0f, 1f)
    val life = fract(timeSec * seed.floatSpeed + seed.phaseOffset)
    val lifeFade = sin(PI.toFloat() * life).coerceIn(0f, 1f).pow(1.25f)
    val alpha = lifeFade * (0.28f + 0.56f * amp) * globalAlphaScale
    if (alpha < 0.04f) return null

    val sway = sin((timeSec * 1.4f + seed.phaseOffset * 6.28f)) * seed.lateralSway
    val u = fract(seed.baseU + timeSec * seed.driftSpeed + sway)
    val pt = samplePerimeterPoint(u, left, top, right, bottom, cornerRadius)

    val inwardTravel = maxInwardPx * seed.reachFactor * (0.42f + 0.58f * amp)
    val inward = minInwardPx + life.pow(0.88f) * inwardTravel
    val coreRadius = baseCoreRadiusPx * seed.sizeFactor * (0.72f + 0.36f * amp) * (0.70f + 0.35f * lifeFade)
    val color = lerp(OverlayPalette.WaveShimmerTip, OverlayPalette.WaveMoteCore, 0.35f + 0.50f * seed.tintT)

    return LiquidParticleSample(
        x = pt.x + pt.nx * inward,
        y = pt.y + pt.ny * inward,
        coreRadiusPx = coreRadius,
        haloRadiusPx = coreRadius * 3.8f,
        alpha = alpha.coerceIn(0f, 0.90f),
        color = color,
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

    val count = (totalLen / spacingPx).toInt().coerceAtLeast(32)
    return List(count) { i ->
        samplePerimeterPoint(
            u = i.toFloat() / count.toFloat(),
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            cornerRadius = r,
        )
    }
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
    cornerRadius: Dp = 28.dp,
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
        WaveBorderMode.IDLE -> 0.16f
        WaveBorderMode.LISTENING -> if (isSpeechActive) {
            (0.48f + rmsNormalized * 0.52f).coerceIn(0.48f, 1f)
        } else {
            (0.20f + rmsNormalized * 0.60f).coerceIn(0.20f, 0.72f)
        }
        WaveBorderMode.SPEAKING -> (0.64f + rmsNormalized * 0.36f).coerceIn(0.64f, 1f)
        WaveBorderMode.FINALIZING -> 0.38f
        WaveBorderMode.SETTLING -> 0.14f
    }

    val animatedAmplitude by animateFloatAsState(
        targetValue = targetAmplitude,
        animationSpec = tween(durationMillis = if (isSpeechActive) 95 else 260),
        label = "liquidAuroraAmplitude",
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
        WaveBorderMode.SETTLING -> 0.42f
        WaveBorderMode.FINALIZING -> 0.78f
        WaveBorderMode.IDLE -> 0.70f
        else -> 1f
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        val insetPx = edgeInset.toPx()
        val cornerPx = cornerRadius.toPx()
        val baseDepthPx = when (mode) {
            WaveBorderMode.SPEAKING -> 18.dp.toPx()
            WaveBorderMode.FINALIZING -> 12.dp.toPx()
            WaveBorderMode.SETTLING -> 7.dp.toPx()
            else -> 10.dp.toPx()
        }
        val dynamicDepthPx = when (mode) {
            WaveBorderMode.SPEAKING -> 46.dp.toPx()
            WaveBorderMode.FINALIZING -> 20.dp.toPx()
            WaveBorderMode.SETTLING -> 10.dp.toPx()
            else -> 20.dp.toPx()
        }

        val motionTime = if (isReducedMotion) 0f else effectiveTimeSec
        val breath = if (isReducedMotion) 0.5f else (sin(motionTime * 1.9f) * 0.5f + 0.5f)
        val phase = if (isReducedMotion) {
            0.12f
        } else {
            val speed = when (mode) {
                WaveBorderMode.SPEAKING -> 0.42f
                WaveBorderMode.FINALIZING -> 0.65f
                else -> 0.18f + effectiveAmplitude * 0.22f
            }
            (motionTime * speed) % 1f
        }

        val waveAmp = if (isReducedMotion) {
            effectiveAmplitude
        } else {
            (effectiveAmplitude * (0.90f + 0.14f * breath)).coerceIn(0.12f, 1f)
        }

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
                0.45f + 0.10f * sin((u * 2f * PI).toFloat() * 3f)
            } else {
                computeWaveHeight(u, phase)
            }
            computeWaveReachPx(baseDepthPx, dynamicDepthPx, wh, waveAmp)
        }

        // Layer 1: Silky 30-step continuous feathered liquid blue wave wash.
        // Zero dots, zero ASCII blocks, zero gaps, zero corner seams.
        val gradientSteps = 30
        val peakEdgeAlpha = ((0.38f + 0.34f * waveAmp) * globalAlphaScale).coerceIn(0.14f, 0.72f)
        val ringPath = Path()
        var prevAlpha = 0f

        for (step in gradientSteps downTo 1) {
            val depthFrac = step.toFloat() / gradientSteps.toFloat()
            val edgeProx = (1f - depthFrac).coerceIn(0f, 1f)
            val targetAlpha = peakEdgeAlpha * edgeProx.pow(1.85f)
            val stepAlpha = ((targetAlpha - prevAlpha) / (1f - prevAlpha)).coerceIn(0f, 1f)
            prevAlpha = targetAlpha
            if (stepAlpha < 0.0015f) continue

            val bandColor = when {
                edgeProx > 0.72f -> lerp(
                    OverlayPalette.WaveCore,
                    OverlayPalette.WaveDeepEdge,
                    (edgeProx - 0.72f) / 0.28f,
                )
                edgeProx > 0.40f -> lerp(
                    OverlayPalette.WaveBrightCrest,
                    OverlayPalette.WaveCore,
                    (edgeProx - 0.40f) / 0.32f,
                )
                edgeProx > 0.18f -> lerp(
                    OverlayPalette.WavePeakGlow,
                    OverlayPalette.WaveBrightCrest,
                    (edgeProx - 0.18f) / 0.22f,
                )
                else -> lerp(
                    OverlayPalette.WaveShimmerTip,
                    OverlayPalette.WavePeakGlow,
                    edgeProx / 0.18f,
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

        // Layer 2: Travelling luminous aurora bloom pools (Google Assistant / Gemini energy glow).
        val bloomCount = 6
        val baseBloomRadius = (w * (0.24f + 0.16f * waveAmp)).coerceAtLeast(60.dp.toPx())
        for (i in 0 until bloomCount) {
            val uOffset = i.toFloat() / bloomCount.toFloat()
            val dir = if (i % 2 == 0) 1f else -1f
            val bloomU = fract(uOffset + phase * (0.62f + 0.12f * (i % 3)) * dir)
            val center = samplePerimeterPoint(
                u = bloomU,
                left = insetPx,
                top = insetPx,
                right = w - insetPx,
                bottom = h - insetPx,
                cornerRadius = cornerPx,
            )
            val pulse = if (isReducedMotion) {
                0.85f
            } else {
                0.76f + 0.24f * sin(motionTime * (1.8f + 0.45f * i) + i * 1.4f)
            }
            val bloomRadius = baseBloomRadius * (0.85f + 0.30f * pulse)
            val bloomColor = auroraColorAt(bloomU, phase)
            val bloomAlpha = ((0.18f + 0.22f * waveAmp) * pulse * globalAlphaScale).coerceIn(0f, 0.46f)

            drawCircle(
                brush = Brush.radialGradient(
                    0f to bloomColor.copy(alpha = bloomAlpha),
                    0.32f to bloomColor.copy(alpha = bloomAlpha * 0.56f),
                    0.68f to OverlayPalette.WaveShimmerTip.copy(alpha = bloomAlpha * 0.16f),
                    1f to Color.Transparent,
                    center = Offset(center.x, center.y),
                    radius = bloomRadius,
                ),
                radius = bloomRadius,
                center = Offset(center.x, center.y),
            )
        }

        // Layer 3: Polished optical glass rim light hugging the display perimeter.
        val rimAngleDeg = if (isReducedMotion) 24f else (motionTime * 46f) % 360f
        val rimAlpha = ((0.44f + 0.46f * waveAmp) * globalAlphaScale).coerceIn(0.18f, 0.92f)
        val rimColors = listOf(
            OverlayPalette.WaveDeepEdge.copy(alpha = rimAlpha * 0.85f),
            OverlayPalette.WaveCore.copy(alpha = rimAlpha),
            OverlayPalette.WavePeakGlow.copy(alpha = rimAlpha),
            OverlayPalette.WaveCyanAccent.copy(alpha = rimAlpha * 0.95f),
            OverlayPalette.WaveIceHighlight.copy(alpha = rimAlpha * 0.92f),
            OverlayPalette.WaveBrightCrest.copy(alpha = rimAlpha),
            OverlayPalette.WaveDeepEdge.copy(alpha = rimAlpha * 0.85f),
        )
        val rimMatrix = Matrix().apply {
            setRotate(rimAngleDeg, w * 0.5f, h * 0.5f)
        }
        val rimShader = SweepGradient(
            w * 0.5f,
            h * 0.5f,
            rimColors.map { it.toArgb() }.toIntArray(),
            null,
        ).apply {
            setLocalMatrix(rimMatrix)
        }
        val rimBrush = ShaderBrush(rimShader)

        val softStrokePx = (5.0f + 3.0f * waveAmp).dp.toPx()
        drawRoundRect(
            brush = rimBrush,
            topLeft = Offset(insetPx, insetPx),
            size = Size(w - 2f * insetPx, h - 2f * insetPx),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            alpha = 0.44f,
            style = Stroke(width = softStrokePx),
        )
        val crispStrokePx = (1.6f + 1.0f * waveAmp).dp.toPx()
        drawRoundRect(
            brush = rimBrush,
            topLeft = Offset(insetPx + 0.6.dp.toPx(), insetPx + 0.6.dp.toPx()),
            size = Size(
                (w - 2f * insetPx - 1.2.dp.toPx()).coerceAtLeast(1f),
                (h - 2f * insetPx - 1.2.dp.toPx()).coerceAtLeast(1f),
            ),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            alpha = 0.90f,
            style = Stroke(width = crispStrokePx),
        )

        // Layer 4: Delicate minimal luminous micro-particles drifting gently from the glowing edge.
        val particleTime = if (isReducedMotion) 0.35f else effectiveTimeSec
        val minInwardPx = 3.dp.toPx()
        val maxInwardPx = when (mode) {
            WaveBorderMode.SPEAKING -> 46.dp.toPx()
            WaveBorderMode.FINALIZING -> 22.dp.toPx()
            WaveBorderMode.SETTLING -> 12.dp.toPx()
            else -> 20.dp.toPx()
        }
        val baseCoreRadiusPx = 1.15.dp.toPx()
        val activeSeedCount = when (mode) {
            WaveBorderMode.SPEAKING -> PARTICLE_SEEDS.size
            WaveBorderMode.FINALIZING -> 18
            WaveBorderMode.SETTLING -> 10
            else -> 16
        }

        for (i in 0 until activeSeedCount) {
            val particle = computeParticleSample(
                seed = PARTICLE_SEEDS[i],
                timeSec = particleTime,
                amplitude = waveAmp,
                globalAlphaScale = globalAlphaScale,
                left = insetPx,
                top = insetPx,
                right = w - insetPx,
                bottom = h - insetPx,
                cornerRadius = cornerPx,
                minInwardPx = minInwardPx,
                maxInwardPx = maxInwardPx,
                baseCoreRadiusPx = baseCoreRadiusPx,
            ) ?: continue

            val center = Offset(particle.x, particle.y)
            drawCircle(
                brush = Brush.radialGradient(
                    0f to particle.color.copy(alpha = particle.alpha * 0.48f),
                    0.42f to OverlayPalette.WavePeakGlow.copy(alpha = particle.alpha * 0.18f),
                    1f to Color.Transparent,
                    center = center,
                    radius = particle.haloRadiusPx,
                ),
                radius = particle.haloRadiusPx,
                center = center,
            )
            drawCircle(
                color = particle.color.copy(alpha = particle.alpha),
                radius = particle.coreRadiusPx,
                center = center,
            )
        }
    }
}

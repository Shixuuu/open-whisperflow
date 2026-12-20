package org.openwhisperflow.app.ui.overlay

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val glyph: String = "0",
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

private data class SmokeVeilSpec(
    val steps: Int,
    val reachScale: Float,
    val alphaScale: Float,
    val freq1: Float,
    val freq2: Float,
    val freq3: Float,
    val speed1: Float,
    val speed2: Float,
    val speed3: Float,
    val phaseOffset: Float,
    val innerColor: Color,
    val midColor: Color,
    val outerColor: Color,
    val featherPower: Float,
)

enum class WaveBorderMode {
    IDLE,
    LISTENING,
    SPEAKING,
    FINALIZING,
    SETTLING,
}

private val SMOKE_VEILS: List<SmokeVeilSpec> = listOf(
    // Outer deep sapphire mist
    SmokeVeilSpec(
        steps = 18,
        reachScale = 1.05f,
        alphaScale = 0.72f,
        freq1 = 1f,
        freq2 = 2f,
        freq3 = 4f,
        speed1 = -0.68f,
        speed2 = 0.52f,
        speed3 = -0.85f,
        phaseOffset = 0.0f,
        innerColor = OverlayPalette.WavePeakGlow,
        midColor = OverlayPalette.WaveCore,
        outerColor = OverlayPalette.WaveDeepEdge,
        featherPower = 2.0f,
    ),
    // Mid counter-drifting smoke ribbon
    SmokeVeilSpec(
        steps = 14,
        reachScale = 0.86f,
        alphaScale = 0.46f,
        freq1 = 2f,
        freq2 = 3f,
        freq3 = 5f,
        speed1 = 0.84f,
        speed2 = -0.62f,
        speed3 = 1.05f,
        phaseOffset = 0.34f,
        innerColor = OverlayPalette.WaveCyanAccent,
        midColor = OverlayPalette.WaveBrightCrest,
        outerColor = OverlayPalette.WaveCore,
        featherPower = 1.75f,
    ),
    // Delicate inner wisp crest
    SmokeVeilSpec(
        steps = 10,
        reachScale = 0.64f,
        alphaScale = 0.28f,
        freq1 = 3f,
        freq2 = 5f,
        freq3 = 7f,
        speed1 = -1.02f,
        speed2 = 0.78f,
        speed3 = -1.24f,
        phaseOffset = 0.67f,
        innerColor = OverlayPalette.WaveIceHighlight,
        midColor = OverlayPalette.WaveShimmerTip,
        outerColor = OverlayPalette.WavePeakGlow,
        featherPower = 1.6f,
    ),
)

private val PARTICLE_SEEDS: List<ParticleSeed> = List(32) { idx ->
    val f1 = fract(sin((idx + 1) * 12.9898f) * 43758.547f)
    val f2 = fract(sin((idx + 1) * 78.233f) * 24634.635f)
    val f3 = fract(sin((idx + 1) * 39.425f) * 19283.47f)
    val f4 = fract(sin((idx + 1) * 93.117f) * 31415.926f)
    ParticleSeed(
        baseU = (idx.toFloat() / 32f + f1 * 0.025f) % 1f,
        driftSpeed = (if (idx % 2 == 0) 1f else -1f) * (0.004f + f2 * 0.006f),
        floatSpeed = 0.075f + f3 * 0.085f,
        phaseOffset = f4,
        reachFactor = 0.35f + f1 * 0.70f,
        sizeFactor = 0.80f + f2 * 0.45f,
        lateralSway = 0.003f + f3 * 0.006f,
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

private fun computeSmokeWaveHeight(u: Float, phase: Float, spec: SmokeVeilSpec): Float {
    val twoPi = (2.0 * PI).toFloat()
    val w1 = sin(twoPi * (u * spec.freq1 + phase * spec.speed1 + spec.phaseOffset))
    val w2 = sin(twoPi * (u * spec.freq2 + phase * spec.speed2 + spec.phaseOffset * 1.7f))
    val w3 = sin(twoPi * (u * spec.freq3 + phase * spec.speed3 + spec.phaseOffset * 2.3f))
    // Domain-warp w2 slightly by w1 for an organic curling smoke silhouette
    val warped = sin(twoPi * (u * spec.freq2 + w1 * 0.06f + phase * spec.speed2))
    val raw = 0.46f * w1 + 0.28f * w2 + 0.16f * warped + 0.10f * w3
    return ((raw + 1f) * 0.5f).coerceIn(0f, 1f)
}

internal fun computeBitGlyph(seed: ParticleSeed, timeSec: Float): String {
    val flipBucket = floor(timeSec * (0.45f + seed.floatSpeed * 2.0f) + seed.phaseOffset * 11f).toInt()
    val baseBit = if (seed.tintT >= 0.5f) 1 else 0
    return if ((flipBucket + baseBit) and 1 == 0) "0" else "1"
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
    val lifeFade = sin(PI.toFloat() * life).coerceIn(0f, 1f).pow(1.35f)
    val alpha = lifeFade * (0.18f + 0.42f * amp) * globalAlphaScale
    if (alpha < 0.03f) return null

    val sway = sin(timeSec * 0.65f + seed.phaseOffset * 6.28f) * seed.lateralSway
    val u = fract(seed.baseU + timeSec * seed.driftSpeed + sway)
    val pt = samplePerimeterPoint(u, left, top, right, bottom, cornerRadius)

    val inwardTravel = maxInwardPx * seed.reachFactor * (0.45f + 0.55f * amp)
    val inward = minInwardPx + life.pow(0.92f) * inwardTravel
    val coreRadius = baseCoreRadiusPx * seed.sizeFactor * (0.72f + 0.36f * amp) * (0.72f + 0.32f * lifeFade)
    val color = lerp(OverlayPalette.WaveShimmerTip, OverlayPalette.WaveMoteCore, 0.30f + 0.55f * seed.tintT)

    return LiquidParticleSample(
        x = pt.x + pt.nx * inward,
        y = pt.y + pt.ny * inward,
        coreRadiusPx = coreRadius,
        haloRadiusPx = coreRadius * 3.0f,
        alpha = alpha.coerceIn(0f, 0.65f),
        color = color,
        glyph = computeBitGlyph(seed, timeSec),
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

private fun DrawScope.drawSmokeVeil(
    spec: SmokeVeilSpec,
    perimeter: List<PerimeterPoint>,
    ringPath: Path,
    baseDepthPx: Float,
    dynamicDepthPx: Float,
    phase: Float,
    waveAmp: Float,
    peakEdgeAlpha: Float,
    isReducedMotion: Boolean,
) {
    val w = size.width
    val h = size.height
    val reaches = FloatArray(perimeter.size) { i ->
        val u = perimeter[i].u
        val wh = if (isReducedMotion) {
            0.46f + 0.14f * sin((u * 2f * PI).toFloat() * spec.freq1 + spec.phaseOffset * 6.28f)
        } else {
            computeSmokeWaveHeight(u, phase, spec)
        }
        computeWaveReachPx(
            baseDepthPx = baseDepthPx * spec.reachScale,
            dynamicDepthPx = dynamicDepthPx * spec.reachScale,
            waveHeight = wh,
            amplitude = waveAmp,
        )
    }

    val veilPeakAlpha = (peakEdgeAlpha * spec.alphaScale).coerceIn(0f, 0.55f)
    var prevAlpha = 0f

    for (step in spec.steps downTo 1) {
        val depthFrac = step.toFloat() / spec.steps.toFloat()
        val edgeProx = (1f - depthFrac).coerceIn(0f, 1f)
        val targetAlpha = veilPeakAlpha * edgeProx.pow(spec.featherPower)
        val stepAlpha = ((targetAlpha - prevAlpha) / (1f - prevAlpha)).coerceIn(0f, 1f)
        prevAlpha = targetAlpha
        if (stepAlpha < 0.0012f) continue

        val bandColor = when {
            edgeProx > 0.58f -> lerp(spec.midColor, spec.outerColor, (edgeProx - 0.58f) / 0.42f)
            else -> lerp(spec.innerColor, spec.midColor, edgeProx / 0.58f)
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
            val reach = reaches[i] * depthFrac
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
        WaveBorderMode.IDLE -> 0.14f
        WaveBorderMode.LISTENING -> if (isSpeechActive) {
            (0.40f + rmsNormalized * 0.56f).coerceIn(0.40f, 1f)
        } else {
            (0.16f + rmsNormalized * 0.45f).coerceIn(0.16f, 0.62f)
        }
        WaveBorderMode.SPEAKING -> (0.54f + rmsNormalized * 0.46f).coerceIn(0.54f, 1f)
        WaveBorderMode.FINALIZING -> 0.30f
        WaveBorderMode.SETTLING -> 0.12f
    }

    val animatedAmplitude by animateFloatAsState(
        targetValue = targetAmplitude,
        animationSpec = tween(durationMillis = if (isSpeechActive) 180 else 420),
        label = "smokeWaveAmplitude",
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
        WaveBorderMode.SETTLING -> 0.38f
        WaveBorderMode.FINALIZING -> 0.72f
        WaveBorderMode.IDLE -> 0.62f
        else -> 0.90f
    }

    val bitPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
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
            WaveBorderMode.SPEAKING -> 14.dp.toPx()
            WaveBorderMode.FINALIZING -> 10.dp.toPx()
            WaveBorderMode.SETTLING -> 6.dp.toPx()
            else -> 8.dp.toPx()
        }
        val dynamicDepthPx = when (mode) {
            WaveBorderMode.SPEAKING -> 38.dp.toPx()
            WaveBorderMode.FINALIZING -> 18.dp.toPx()
            WaveBorderMode.SETTLING -> 9.dp.toPx()
            else -> 18.dp.toPx()
        }

        val motionTime = if (isReducedMotion) 0f else effectiveTimeSec
        val breath = if (isReducedMotion) 0.5f else (sin(motionTime * 0.75f) * 0.5f + 0.5f)
        // Calm, minimal drift speed (~3x slower than before)
        val phase = if (isReducedMotion) {
            0.12f
        } else {
            val speed = when (mode) {
                WaveBorderMode.SPEAKING -> 0.095f
                WaveBorderMode.FINALIZING -> 0.14f
                else -> 0.045f + effectiveAmplitude * 0.045f
            }
            (motionTime * speed) % 1f
        }

        val waveAmp = if (isReducedMotion) {
            effectiveAmplitude
        } else {
            (effectiveAmplitude * (0.92f + 0.10f * breath)).coerceIn(0.10f, 1f)
        }

        val perimeter = buildRoundedRectPerimeter(
            left = insetPx,
            top = insetPx,
            right = w - insetPx,
            bottom = h - insetPx,
            cornerRadius = cornerPx,
            spacingPx = 9.dp.toPx(),
        )
        if (perimeter.isEmpty()) return@Canvas

        // Layers 1-3: Layered continuous organic wave-smoke veils (zero circular blobs).
        val peakEdgeAlpha = ((0.30f + 0.28f * waveAmp) * globalAlphaScale).coerceIn(0.12f, 0.56f)
        val ringPath = Path()
        for (spec in SMOKE_VEILS) {
            drawSmokeVeil(
                spec = spec,
                perimeter = perimeter,
                ringPath = ringPath,
                baseDepthPx = baseDepthPx,
                dynamicDepthPx = dynamicDepthPx,
                phase = phase,
                waveAmp = waveAmp,
                peakEdgeAlpha = peakEdgeAlpha,
                isReducedMotion = isReducedMotion,
            )
        }

        // Layer 4: Subtle, slow-sweeping optical edge hairline.
        val rimAngleDeg = if (isReducedMotion) 24f else (motionTime * 11f) % 360f
        val rimAlpha = ((0.28f + 0.34f * waveAmp) * globalAlphaScale).coerceIn(0.14f, 0.68f)
        val rimColors = listOf(
            OverlayPalette.WaveDeepEdge.copy(alpha = rimAlpha * 0.78f),
            OverlayPalette.WaveCore.copy(alpha = rimAlpha * 0.92f),
            OverlayPalette.WavePeakGlow.copy(alpha = rimAlpha),
            OverlayPalette.WaveCyanAccent.copy(alpha = rimAlpha * 0.85f),
            OverlayPalette.WaveIceHighlight.copy(alpha = rimAlpha * 0.82f),
            OverlayPalette.WaveBrightCrest.copy(alpha = rimAlpha * 0.92f),
            OverlayPalette.WaveDeepEdge.copy(alpha = rimAlpha * 0.78f),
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

        drawRoundRect(
            brush = rimBrush,
            topLeft = Offset(insetPx, insetPx),
            size = Size(w - 2f * insetPx, h - 2f * insetPx),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            alpha = 0.30f,
            style = Stroke(width = (3.4f + 1.8f * waveAmp).dp.toPx()),
        )
        drawRoundRect(
            brush = rimBrush,
            topLeft = Offset(insetPx + 0.5.dp.toPx(), insetPx + 0.5.dp.toPx()),
            size = Size(
                (w - 2f * insetPx - 1.0.dp.toPx()).coerceAtLeast(1f),
                (h - 2f * insetPx - 1.0.dp.toPx()).coerceAtLeast(1f),
            ),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            alpha = 0.68f,
            style = Stroke(width = (1.1f + 0.7f * waveAmp).dp.toPx()),
        )

        // Layer 5: Minimal drifting ASCII bit particles (0 / 1) — zero circles.
        val particleTime = if (isReducedMotion) 0.35f else effectiveTimeSec
        val minInwardPx = 5.dp.toPx()
        val maxInwardPx = when (mode) {
            WaveBorderMode.SPEAKING -> 48.dp.toPx()
            WaveBorderMode.FINALIZING -> 24.dp.toPx()
            WaveBorderMode.SETTLING -> 14.dp.toPx()
            else -> 26.dp.toPx()
        }
        val baseBitSizePx = 10.sp.toPx()
        val activeSeedCount = when (mode) {
            WaveBorderMode.SPEAKING -> 26
            WaveBorderMode.FINALIZING -> 16
            WaveBorderMode.SETTLING -> 8
            else -> 18
        }

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            for (i in 0 until activeSeedCount) {
                val seed = PARTICLE_SEEDS[i]
                val particle = computeParticleSample(
                    seed = seed,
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
                    baseCoreRadiusPx = 1.2.dp.toPx(),
                ) ?: continue

                bitPaint.textSize = (baseBitSizePx * seed.sizeFactor).coerceIn(8.sp.toPx(), 13.sp.toPx())
                bitPaint.color = particle.color.copy(alpha = particle.alpha).toArgb()
                val baselineOffset = -(bitPaint.descent() + bitPaint.ascent()) * 0.5f
                native.drawText(particle.glyph, particle.x, particle.y + baselineOffset, bitPaint)
            }
        }
    }
}

package org.openwhisperflow.app.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

enum class ModelBrand {
    COHERE,
    ZIPFORMER,
    MOONSHINE,
    SENSEVOICE,
    PARAKEET,
    WHISPER,
    GENERIC,
}

fun inferModelBrand(nameOrRepo: String, kind: EngineKind? = null): ModelBrand {
    val lower = nameOrRepo.lowercase()
    return when {
        "cohere" in lower || kind == EngineKind.OFFLINE_COHERE -> ModelBrand.COHERE
        "zipformer" in lower || kind == EngineKind.ONLINE_TRANSDUCER -> ModelBrand.ZIPFORMER
        "moonshine" in lower || kind == EngineKind.OFFLINE_MOONSHINE -> ModelBrand.MOONSHINE
        "sense" in lower || kind == EngineKind.OFFLINE_SENSE_VOICE -> ModelBrand.SENSEVOICE
        "parakeet" in lower || "nemo" in lower || kind == EngineKind.OFFLINE_PARAKEET -> ModelBrand.PARAKEET
        "whisper" in lower || kind == EngineKind.OFFLINE_WHISPER -> ModelBrand.WHISPER
        else -> ModelBrand.GENERIC
    }
}

fun shortModelName(displayName: String, kind: EngineKind? = null): String {
    val lower = displayName.lowercase()
    return when {
        "cohere" in lower || kind == EngineKind.OFFLINE_COHERE -> "Cohere"
        "zipformer" in lower && "20m" in lower -> "Zipformer 20M"
        "zipformer" in lower -> "Zipformer"
        "moonshine" in lower && "base" in lower -> "Moonshine Base"
        "moonshine" in lower -> "Moonshine Tiny"
        "sensevoice" in lower || "sense-voice" in lower -> "SenseVoice"
        "parakeet" in lower -> "Parakeet 0.6B"
        "whisper" in lower && "base" in lower -> "Whisper Base"
        "whisper" in lower -> "Whisper Tiny"
        else -> displayName
            .substringAfterLast('/')
            .removePrefix("sherpa-onnx-")
            .replace('-', ' ')
            .trim()
            .ifBlank { displayName }
    }
}

@Composable
fun ModelBrandLogo(
    brand: ModelBrand,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    val colors = WhisperFlowTheme.colors
    val shape = RoundedCornerShape(8.dp)
    val bgColor = when (brand) {
        ModelBrand.COHERE -> if (colors.isDark) Color(0xFF1F1D1A) else Color(0xFFF3EFEA)
        else -> colors.surfaceSubtle
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bgColor)
            .border(1.dp, colors.border, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.62f)) {
            val w = this.size.width
            val h = this.size.height
            when (brand) {
                ModelBrand.COHERE -> {
                    val coral = Color(0xFFD18EE2)
                    val ember = colors.accent
                    val leaf = if (colors.isDark) Color(0xFF39594D) else Color(0xFF2D4A3E)
                    drawRoundRect(
                        color = ember,
                        topLeft = Offset(w * 0.08f, h * 0.14f),
                        size = Size(w * 0.56f, h * 0.34f),
                        cornerRadius = CornerRadius(h * 0.17f, h * 0.17f),
                    )
                    drawCircle(
                        color = coral,
                        radius = w * 0.17f,
                        center = Offset(w * 0.78f, h * 0.31f),
                    )
                    drawRoundRect(
                        color = leaf,
                        topLeft = Offset(w * 0.24f, h * 0.56f),
                        size = Size(w * 0.68f, h * 0.32f),
                        cornerRadius = CornerRadius(h * 0.16f, h * 0.16f),
                    )
                }

                ModelBrand.ZIPFORMER -> {
                    val barW = w * 0.14f
                    val heights = floatArrayOf(0.36f, 0.78f, 0.54f, 0.90f, 0.42f)
                    val step = (w - barW * 5f) / 4f
                    heights.forEachIndexed { i, frac ->
                        val bh = h * frac
                        drawRoundRect(
                            color = if (i == 1 || i == 3) colors.accent else colors.textSecondary,
                            topLeft = Offset(i * (barW + step), (h - bh) / 2f),
                            size = Size(barW, bh),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }

                ModelBrand.MOONSHINE -> {
                    drawCircle(
                        color = colors.accent,
                        radius = w * 0.36f,
                        center = Offset(w * 0.46f, h * 0.52f),
                    )
                    drawCircle(
                        color = bgColor,
                        radius = w * 0.30f,
                        center = Offset(w * 0.62f, h * 0.40f),
                    )
                }

                ModelBrand.SENSEVOICE -> {
                    val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
                    drawArc(
                        color = colors.accent,
                        startAngle = -55f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(w * 0.18f, h * 0.14f),
                        size = Size(w * 0.72f, h * 0.72f),
                        style = stroke,
                    )
                    drawArc(
                        color = colors.textPrimary,
                        startAngle = -45f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(w * 0.32f, h * 0.28f),
                        size = Size(w * 0.44f, h * 0.44f),
                        style = stroke,
                    )
                    drawCircle(
                        color = colors.accent,
                        radius = w * 0.10f,
                        center = Offset(w * 0.34f, h * 0.50f),
                    )
                }

                ModelBrand.PARAKEET -> {
                    val wing = Path().apply {
                        moveTo(w * 0.16f, h * 0.74f)
                        lineTo(w * 0.48f, h * 0.18f)
                        lineTo(w * 0.86f, h * 0.32f)
                        lineTo(w * 0.50f, h * 0.82f)
                        close()
                    }
                    drawPath(path = wing, color = colors.success)
                }

                ModelBrand.WHISPER -> {
                    val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
                    drawCircle(
                        color = colors.textPrimary,
                        radius = w * 0.38f,
                        center = Offset(w * 0.5f, h * 0.5f),
                        style = stroke,
                    )
                    drawCircle(
                        color = colors.accent,
                        radius = w * 0.14f,
                        center = Offset(w * 0.5f, h * 0.5f),
                    )
                }

                ModelBrand.GENERIC -> {
                    val stroke = Stroke(width = w * 0.10f)
                    drawCircle(
                        color = colors.textSecondary,
                        radius = w * 0.32f,
                        center = Offset(w * 0.5f, h * 0.5f),
                        style = stroke,
                    )
                }
            }
        }
    }
}

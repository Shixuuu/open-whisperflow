package org.openwhisperflow.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
data class WhisperFlowColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val surfaceHover: Color,
    val border: Color,
    val borderStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentSubtle: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
)

val LightWhisperFlowColors = WhisperFlowColors(
    isDark = false,
    canvas = Color(0xFFFFFFFF),
    surface = Color(0xFFFBFBFB),
    surfaceSubtle = Color(0xFFF6F7F9),
    surfaceHover = Color(0xFFEFEFED),
    border = Color(0x2637352F),
    borderStrong = Color(0x4037352F),
    textPrimary = Color(0xFF373530),
    textSecondary = Color(0xFF787774),
    textTertiary = Color(0xFF9B9A97),
    accent = Color(0xFF2383E2),
    accentSubtle = Color(0x1F2383E2),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF0F7B6C),
    warning = Color(0xFFD9730D),
    danger = Color(0xFFE03E3E),
)

val DarkWhisperFlowColors = WhisperFlowColors(
    isDark = true,
    canvas = Color(0xFF191919),
    surface = Color(0xFF202020),
    surfaceSubtle = Color(0xFF262626),
    surfaceHover = Color(0xFF2F2F2F),
    border = Color(0xFF373737),
    borderStrong = Color(0xFF4A4A4A),
    textPrimary = Color(0xFFE6E6E6),
    textSecondary = Color(0xFF9B9B9B),
    textTertiary = Color(0xFF6E6E6E),
    accent = Color(0xFF3B82F6),
    accentSubtle = Color(0x293B82F6),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF4DAB9A),
    warning = Color(0xFFE9A04A),
    danger = Color(0xFFEB5757),
)

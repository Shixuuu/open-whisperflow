package org.openwhisperflow.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

val UmberEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
val UmberEaseStandard = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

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
    surface = Color(0xFFF6F5F4),
    surfaceSubtle = Color(0xFFF0EDED),
    surfaceHover = Color(0xFFE6E1DA),
    border = Color(0xFFE6E1DA),
    borderStrong = Color(0xFFD3CCC2),
    textPrimary = Color(0xFF14110E),
    textSecondary = Color(0xFF615D59),
    textTertiary = Color(0xFF8A847A),
    accent = Color(0xFFB04F14),
    accentSubtle = Color(0xFFFDF4ED),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF1AAE39),
    warning = Color(0xFFB34D00),
    danger = Color(0xFFD92D20),
)

val DarkWhisperFlowColors = WhisperFlowColors(
    isDark = true,
    canvas = Color(0xFF0C0B0A),
    surface = Color(0xFF151412),
    surfaceSubtle = Color(0xFF1C1A17),
    surfaceHover = Color(0xFF26231F),
    border = Color(0xFF26231F),
    borderStrong = Color(0xFF37332D),
    textPrimary = Color(0xFFEFECE6),
    textSecondary = Color(0xFF9C968C),
    textTertiary = Color(0xFF8A847A),
    accent = Color(0xFFF09A5E),
    accentSubtle = Color(0xFF2A1A12),
    onAccent = Color(0xFF1A0F08),
    success = Color(0xFF4EC96A),
    warning = Color(0xFFFF9F45),
    danger = Color(0xFFF4796C),
)

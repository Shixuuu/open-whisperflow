package org.openwhisperflow.app.ui.overlay

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal object AstryxTokens {
    val CutoutBlack = Color(0xFF000000)
    val PillCore = Color(0xFF0F0F0F)
    val ElevatedSurface = Color(0xFF191919)
    val PressedSurface = Color(0xFF242424)
    val HairlineBorder = Color(0xFF333333)

    val PrimaryText = Color(0xFFFFFFFF)
    val LiveTailText = Color(0xFFA3A3A3)
    val SecondaryText = Color(0xFF868686)
    val DisabledText = Color(0xFF737373)
    val ErrorText = Color(0xFFFCA5A5)
    val CancelIcon = Color(0xFFE5E5E5)

    val AccentBlue = Color(0xFF3B82F6)
    val AccentBlueSoft = Color(0xFF60A5FA)
    val SendActiveFill = Color(0xFF2563EB)
    val SendDisabledFill = Color(0xFF1F1F1F)
    val CountdownBadgeText = Color(0xFFDBEAFE)
    val CountdownTrack = Color(0x3860A5FA)
    val CountdownArc = Color(0xFF60A5FA)
    val WaveformIdle = Color(0xFF525252)

    val ExpandedPillRadius = 28.dp
    val EditFieldRadius = 16.dp
    val ExpandedPillShape = RoundedCornerShape(ExpandedPillRadius)
    val EditFieldShape = RoundedCornerShape(EditFieldRadius)
    val ButtonShape = CircleShape

    val MaxPillWidth = 380.dp
    val OuterHorizontalPadding = 12.dp
    val OuterTopMargin = 6.dp
    val PillHorizontalPadding = 20.dp
    val PillTopPadding = 6.dp
    val PillBottomPadding = 14.dp
    val HeaderInsetPadding = 6.dp
    val CutoutDefaultHeight = 36.dp
    val CutoutMinHeight = 32.dp
    val CutoutMaxHeight = 46.dp
    val CutoutCenterZoneWidth = 48.dp
    val CutoutBlendDistance = 24.dp
    val BorderWidth = 1.dp

    val StandardEasing = CubicBezierEasing(0.24f, 1f, 0.4f, 1f)
    val ExitEasing = CubicBezierEasing(0.3f, 0f, 0.6f, 0.6f)

    const val FastDurationMs = 175
    const val MorphDurationMs = 310
    const val EnterDurationMs = 410
    const val ExitDurationMs = 175
    const val TokenFadeDurationMs = 180

    const val TabularNumbersFeature = "tnum"
}

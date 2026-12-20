package org.openwhisperflow.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

private val LocalWhisperFlowColors = staticCompositionLocalOf { LightWhisperFlowColors }
private val LocalWhisperFlowTypography = staticCompositionLocalOf { WhisperFlowTypography() }

object WhisperFlowTheme {
    val colors: WhisperFlowColors
        @Composable
        @ReadOnlyComposable
        get() = LocalWhisperFlowColors.current

    val typography: WhisperFlowTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalWhisperFlowTypography.current
}

@Composable
fun WhisperFlowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkWhisperFlowColors else LightWhisperFlowColors
    val typography = WhisperFlowTypography()

    val materialScheme = if (darkTheme) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            primaryContainer = colors.accentSubtle,
            onPrimaryContainer = colors.accent,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceSubtle,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.border,
            error = colors.danger,
            onError = colors.onAccent,
            surfaceContainerLowest = colors.canvas,
            surfaceContainerLow = colors.surface,
            surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surfaceSubtle,
            surfaceContainerHighest = colors.surfaceHover,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            primaryContainer = colors.accentSubtle,
            onPrimaryContainer = colors.accent,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceSubtle,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.border,
            error = colors.danger,
            onError = colors.onAccent,
            surfaceContainerLowest = colors.canvas,
            surfaceContainerLow = colors.surface,
            surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surfaceSubtle,
            surfaceContainerHighest = colors.surfaceHover,
        )
    }

    val materialTypography = Typography(
        headlineSmall = typography.screenTitle,
        titleMedium = typography.cardTitle,
        bodyMedium = typography.body,
        bodySmall = typography.meta,
        labelMedium = typography.sectionLabel,
        labelSmall = typography.badge,
    )

    CompositionLocalProvider(
        LocalWhisperFlowColors provides colors,
        LocalWhisperFlowTypography provides typography,
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = materialTypography,
            content = content,
        )
    }
}

package org.openwhisperflow.app.ui.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

@Composable
fun HairlineCard(
    modifier: Modifier = Modifier,
    borderColor: Color = WhisperFlowTheme.colors.border,
    containerColor: Color = WhisperFlowTheme.colors.surface,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = containerColor,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

@Composable
fun MonoBadge(
    text: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    toneColor: Color? = null,
) {
    val colors = WhisperFlowTheme.colors
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        highlighted -> colors.accentSubtle
        else -> colors.surfaceSubtle
    }
    val stroke = when {
        highlighted -> colors.accent.copy(alpha = 0.35f)
        else -> colors.border
    }
    val fg = when {
        toneColor != null -> toneColor
        highlighted -> colors.accent
        else -> colors.textSecondary
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, stroke, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = WhisperFlowTheme.typography.badge,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun StatusDot(
    color: Color,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 44.dp,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = WhisperFlowTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = height),
        shape = RoundedCornerShape(9999.dp),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            disabledContainerColor = colors.surfaceSubtle,
            disabledContentColor = colors.textTertiary,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = WhisperFlowTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SecondaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 36.dp,
    contentColor: Color = WhisperFlowTheme.colors.textPrimary,
    borderColor: Color = WhisperFlowTheme.colors.borderStrong,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = WhisperFlowTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = height),
        shape = RoundedCornerShape(9999.dp),
        border = BorderStroke(1.dp, if (enabled) borderColor else colors.border),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.canvas,
            contentColor = contentColor,
            disabledContentColor = colors.textTertiary,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = WhisperFlowTheme.typography.bodyMedium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ThinProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(9999.dp)),
        color = colors.accent,
        trackColor = colors.border,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            style = WhisperFlowTheme.typography.sectionLabel,
            color = WhisperFlowTheme.colors.textTertiary,
        )
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun QuietBottomBar(
    selectedTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val contentColor = if (selected) colors.textPrimary else colors.textTertiary
                val icon = when (tab) {
                    AppTab.HOME -> if (selected) Icons.Rounded.Home else Icons.Outlined.Home
                    AppTab.MODELS -> if (selected) Icons.Rounded.Layers else Icons.Outlined.Layers
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(bounded = true, color = colors.surfaceHover),
                            role = Role.Tab,
                            onClick = { onSelectTab(tab) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = tab.label,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = tab.label,
                            style = if (selected) {
                                WhisperFlowTheme.typography.bodyMedium
                            } else {
                                WhisperFlowTheme.typography.body
                            },
                            color = contentColor,
                        )
                    }
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .width(28.dp)
                                .height(2.dp)
                                .clip(RoundedCornerShape(9999.dp))
                                .background(colors.accent),
                        )
                    }
                }
            }
        }
    }
}

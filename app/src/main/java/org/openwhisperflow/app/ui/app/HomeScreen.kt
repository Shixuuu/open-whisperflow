package org.openwhisperflow.app.ui.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong
import org.openwhisperflow.app.core.MAX_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.MIN_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.ui.theme.UmberEaseOut
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

@Composable
fun HomeScreen(
    state: HomeUiState,
    onDownloadActiveModel: () -> Unit,
    onCancelDownload: () -> Unit,
    onChangeModel: () -> Unit,
    onTryOverlay: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleKeepPrewarmed: (Boolean) -> Unit,
    onToggleAutocorrect: (Boolean) -> Unit = {},
    onSelectOverlayMode: (OverlayPresentationMode) -> Unit = {},
    onSilenceTimeoutChange: (Long) -> Unit = {},
    onRequestNotifications: () -> Unit = {},
    onOpenLiveUpdateSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(18.dp))
        Text(
            text = "WhisperFlow",
            style = typography.screenTitle,
            color = colors.textPrimary,
        )

        Spacer(Modifier.height(22.dp))
        UmberReveal(delayMs = 0) {
            ActiveModelCard(
                state = state,
                onDownload = onDownloadActiveModel,
                onCancelDownload = onCancelDownload,
                onChangeModel = onChangeModel,
            )
        }

        Spacer(Modifier.height(12.dp))
        UmberReveal(delayMs = 40) {
            PrimaryPillButton(
                text = "Try Overlay",
                onClick = onTryOverlay,
                modifier = Modifier.fillMaxWidth(),
                height = 46.dp,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }

        Spacer(Modifier.height(22.dp))
        UmberReveal(delayMs = 80) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OverlayStyleCard(
                    selectedMode = state.overlayPresentationMode,
                    notificationsReady = state.notificationsReady,
                    liveUpdatesPromoted = state.liveUpdatesPromoted,
                    promotionSupported = state.isLiveUpdatesPromotionSupported,
                    onSelectMode = onSelectOverlayMode,
                    onRequestNotifications = onRequestNotifications,
                    onOpenLiveUpdateSettings = onOpenLiveUpdateSettings,
                )

                SilenceTimingCard(
                    silenceTimeoutMs = state.silenceTimeoutMs,
                    onSilenceTimeoutChange = onSilenceTimeoutChange,
                )
            }
        }

        Spacer(Modifier.height(22.dp))
        UmberReveal(delayMs = 120) {
            Column {
                SectionHeader(title = "Setup")
                Spacer(Modifier.height(8.dp))
                HairlineCard(contentPadding = PaddingValues(0.dp)) {
                    SetupRow(
                        title = "Microphone",
                        ready = state.microphoneReady,
                        actionLabel = "Allow",
                        onClick = onRequestMicrophone,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.border)
                    SetupRow(
                        title = "Power Button",
                        ready = state.assistantReady,
                        actionLabel = "Set",
                        onClick = onOpenAssistantSettings,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.border)
                    SetupRow(
                        title = "Accessibility",
                        ready = state.accessibilityReady,
                        actionLabel = "Enable",
                        onClick = onOpenAccessibilitySettings,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        UmberReveal(delayMs = 160) {
            HairlineCard(contentPadding = PaddingValues(0.dp)) {
                ToggleOptionRow(
                    title = "Autocorrect",
                    checked = state.autocorrectEnabled,
                    contentDescription = "Enable contextual autocorrect",
                    onCheckedChange = onToggleAutocorrect,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                ToggleOptionRow(
                    title = "Keep pre-warmed",
                    checked = state.keepPrewarmed,
                    contentDescription = "Keep model pre-warmed",
                    onCheckedChange = onToggleKeepPrewarmed,
                )
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun ActiveModelCard(
    state: HomeUiState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onChangeModel: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val brand = inferModelBrand(state.activeModelName, state.activeModelKind)
    val shortName = shortModelName(state.activeModelName, state.activeModelKind)

    HairlineCard(
        modifier = Modifier.animateContentSize(tween(240, easing = UmberEaseOut)),
        borderColor = if (state.activeModelStatus == ActiveModelStatus.PREWARMED) {
            colors.borderStrong
        } else {
            colors.border
        },
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onChangeModel),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModelBrandLogo(brand = brand, size = 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = shortName,
                    style = typography.cardTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${formatQuantLabel(state.activeModelQuant)} · ${formatByteSize(state.activeModelSizeBytes)}",
                    style = typography.monoMeta,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            ModelActiveIndicator(status = state.activeModelStatus)
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = "Models",
                tint = colors.textTertiary,
                modifier = Modifier.size(15.dp),
            )
        }

        when (state.activeModelStatus) {
            ActiveModelStatus.NOT_DOWNLOADED -> {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SecondaryPillButton(
                        text = "Download",
                        onClick = onDownload,
                        contentColor = colors.accent,
                        borderColor = colors.accent.copy(alpha = 0.5f),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                    )
                }
            }

            ActiveModelStatus.DOWNLOADING -> {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        ThinProgressBar(fraction = state.downloadFraction)
                        Spacer(Modifier.height(4.dp))
                        val pct = (state.downloadFraction * 100f).toInt().coerceIn(0, 100)
                        Text(
                            text = "${formatByteSize(state.downloadBytesRead)} / ${formatByteSize(state.activeModelSizeBytes)} · $pct%",
                            style = typography.monoMeta,
                            color = colors.textSecondary,
                        )
                    }
                    IconButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Cancel download",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            ActiveModelStatus.FAILED -> {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.engineError ?: "Failed to load",
                        style = typography.meta,
                        color = colors.danger,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    SecondaryPillButton(
                        text = "Retry",
                        onClick = onDownload,
                        contentColor = colors.danger,
                        borderColor = colors.danger.copy(alpha = 0.4f),
                    )
                }
            }

            ActiveModelStatus.PREWARMED,
            ActiveModelStatus.WARMING,
            ActiveModelStatus.READY_IDLE,
            -> Unit
        }
    }
}

@Composable
private fun SilenceTimingCard(
    silenceTimeoutMs: Long,
    onSilenceTimeoutChange: (Long) -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val clamped = silenceTimeoutMs.coerceIn(MIN_SILENCE_TIMEOUT_MS, MAX_SILENCE_TIMEOUT_MS)
    val secondsFloat = clamped / 1_000f

    HairlineCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Auto-send silence",
                style = typography.cardTitle,
                color = colors.textPrimary,
            )
            Text(
                text = formatSilenceSeconds(clamped),
                style = typography.monoMeta,
                color = colors.accent,
            )
        }
        Spacer(Modifier.height(4.dp))
        Slider(
            value = secondsFloat,
            onValueChange = { raw ->
                val snappedHalfSec = (raw * 2f).roundToLong() * 500L
                onSilenceTimeoutChange(
                    snappedHalfSec.coerceIn(MIN_SILENCE_TIMEOUT_MS, MAX_SILENCE_TIMEOUT_MS),
                )
            },
            valueRange = (MIN_SILENCE_TIMEOUT_MS / 1_000f)..(MAX_SILENCE_TIMEOUT_MS / 1_000f),
            steps = 17,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Auto-send silence timing" },
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.borderStrong,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun SetupRow(
    title: String,
    ready: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = if (ready) colors.success else colors.warning)
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            style = typography.cardTitle,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (!ready) {
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = typography.meta,
                    color = colors.accent,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun OverlayStyleCard(
    selectedMode: OverlayPresentationMode,
    notificationsReady: Boolean,
    liveUpdatesPromoted: Boolean,
    promotionSupported: Boolean,
    onSelectMode: (OverlayPresentationMode) -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenLiveUpdateSettings: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val needsNotificationPermission =
        selectedMode == OverlayPresentationMode.DYNAMIC_ISLAND && !notificationsReady
    val needsPromotionSettings =
        selectedMode == OverlayPresentationMode.DYNAMIC_ISLAND &&
            notificationsReady &&
            promotionSupported &&
            !liveUpdatesPromoted

    HairlineCard(
        modifier = Modifier.animateContentSize(tween(220, easing = UmberEaseOut)),
        contentPadding = PaddingValues(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surfaceSubtle)
                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OverlayModeSegment(
                label = "Full-Screen",
                selected = selectedMode == OverlayPresentationMode.FULL_SCREEN,
                onClick = { onSelectMode(OverlayPresentationMode.FULL_SCREEN) },
                modifier = Modifier.weight(1f),
            )
            OverlayModeSegment(
                label = "Dynamic Island",
                selected = selectedMode == OverlayPresentationMode.DYNAMIC_ISLAND,
                onClick = { onSelectMode(OverlayPresentationMode.DYNAMIC_ISLAND) },
                modifier = Modifier.weight(1f),
            )
        }
        if (needsNotificationPermission || needsPromotionSettings) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.border)
            Spacer(Modifier.height(10.dp))
            val actionTitle = if (needsNotificationPermission) "Notifications" else "Live Updates"
            val actionLabel = if (needsNotificationPermission) "Allow" else "Enable"
            val onAction = if (needsNotificationPermission) {
                onRequestNotifications
            } else {
                onOpenLiveUpdateSettings
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onAction)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(color = colors.warning, size = 6.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = actionTitle,
                    style = typography.meta,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = typography.meta,
                        color = colors.accent,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    val shape = RoundedCornerShape(6.dp)
    val bg by animateColorAsState(
        targetValue = when {
            selected && colors.isDark -> colors.surfaceHover
            selected -> colors.canvas
            else -> Color.Transparent
        },
        animationSpec = tween(180, easing = UmberEaseOut),
        label = "segmentBg",
    )
    val stroke by animateColorAsState(
        targetValue = if (selected) colors.borderStrong else Color.Transparent,
        animationSpec = tween(180, easing = UmberEaseOut),
        label = "segmentStroke",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) colors.textPrimary else colors.textSecondary,
        animationSpec = tween(180, easing = UmberEaseOut),
        label = "segmentText",
    )
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, stroke, shape)
            .semantics { this.selected = selected }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true, color = colors.surfaceHover),
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = if (selected) {
                WhisperFlowTheme.typography.bodyMedium
            } else {
                WhisperFlowTheme.typography.body
            },
            color = textColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun ToggleOptionRow(
    title: String,
    checked: Boolean,
    contentDescription: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = typography.cardTitle,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .scale(0.84f)
                .semantics { this.contentDescription = contentDescription },
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                checkedBorderColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedTrackColor = colors.surfaceSubtle,
                uncheckedBorderColor = colors.borderStrong,
            ),
        )
    }
}

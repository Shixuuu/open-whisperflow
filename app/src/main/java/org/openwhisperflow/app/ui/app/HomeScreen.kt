package org.openwhisperflow.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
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
import org.openwhisperflow.app.core.OverlayPresentationMode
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
    onSelectOverlayMode: (OverlayPresentationMode) -> Unit = {},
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
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "WhisperFlow",
                style = typography.screenTitle,
                color = colors.textPrimary,
            )
            EngineStatusPill(state.activeModelStatus)
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader(title = "Active Model")
        Spacer(Modifier.height(8.dp))
        ActiveModelCard(
            state = state,
            onDownload = onDownloadActiveModel,
            onCancelDownload = onCancelDownload,
            onChangeModel = onChangeModel,
        )

        Spacer(Modifier.height(16.dp))
        PrimaryPillButton(
            text = "Try Dictation Overlay",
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
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Long-press power button anytime to dictate.",
            style = typography.meta,
            color = colors.textSecondary,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        Spacer(Modifier.height(24.dp))
        SectionHeader(title = "Overlay Style")
        Spacer(Modifier.height(8.dp))
        OverlayStyleCard(
            selectedMode = state.overlayPresentationMode,
            notificationsReady = state.notificationsReady,
            liveUpdatesPromoted = state.liveUpdatesPromoted,
            promotionSupported = state.isLiveUpdatesPromotionSupported,
            onSelectMode = onSelectOverlayMode,
            onRequestNotifications = onRequestNotifications,
            onOpenLiveUpdateSettings = onOpenLiveUpdateSettings,
        )

        Spacer(Modifier.height(28.dp))
        SectionHeader(title = "System Setup")
        Spacer(Modifier.height(8.dp))
        HairlineCard(contentPadding = PaddingValues(0.dp)) {
            SetupRow(
                title = "Microphone access",
                subtitle = if (state.microphoneReady) "Granted" else "Required to capture speech",
                ready = state.microphoneReady,
                actionLabel = if (state.microphoneReady) "Ready" else "Allow",
                onClick = onRequestMicrophone,
            )
            HorizontalDivider(thickness = 1.dp, color = colors.border)
            SetupRow(
                title = "Power Button Trigger",
                subtitle = if (state.assistantReady) "Default Digital Assistant" else "Set as Default Digital Assistant",
                ready = state.assistantReady,
                actionLabel = if (state.assistantReady) "Default" else "Set up",
                onClick = onOpenAssistantSettings,
            )
            HorizontalDivider(thickness = 1.dp, color = colors.border)
            SetupRow(
                title = "Text Injection",
                subtitle = if (state.accessibilityReady) "Accessibility Service enabled" else "Enable Accessibility Service",
                ready = state.accessibilityReady,
                actionLabel = if (state.accessibilityReady) "Enabled" else "Enable",
                onClick = onOpenAccessibilitySettings,
            )
        }

        Spacer(Modifier.height(16.dp))
        KeepPrewarmedRow(
            checked = state.keepPrewarmed,
            onCheckedChange = onToggleKeepPrewarmed,
        )

        Spacer(Modifier.height(28.dp))
        Text(
            text = "Open source · Local only · Zero audio leaves device.",
            style = typography.meta,
            color = colors.textTertiary,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun EngineStatusPill(status: ActiveModelStatus) {
    val colors = WhisperFlowTheme.colors
    val (dotColor, label) = when (status) {
        ActiveModelStatus.PREWARMED -> colors.success to "Pre-warmed"
        ActiveModelStatus.WARMING -> colors.accent to "Warming…"
        ActiveModelStatus.READY_IDLE -> colors.success to "Ready"
        ActiveModelStatus.DOWNLOADING -> colors.accent to "Downloading"
        ActiveModelStatus.NOT_DOWNLOADED -> colors.warning to "Not downloaded"
        ActiveModelStatus.FAILED -> colors.danger to "Error"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusDot(color = dotColor)
        Text(
            text = label,
            style = WhisperFlowTheme.typography.meta,
            color = colors.textSecondary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveModelCard(
    state: HomeUiState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onChangeModel: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography

    HairlineCard(
        borderColor = if (state.activeModelStatus == ActiveModelStatus.PREWARMED) {
            colors.borderStrong
        } else {
            colors.border
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.activeModelName,
                    style = typography.cardTitle,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MonoBadge(
                        text = formatQuantLabel(state.activeModelQuant),
                        highlighted = true,
                    )
                    MonoBadge(text = formatByteSize(state.activeModelSizeBytes))
                    MonoBadge(
                        text = if (state.activeModelLanguageCount == 1) {
                            "EN"
                        } else {
                            "${state.activeModelLanguageCount} langs"
                        },
                    )
                    if (state.activeModelStreaming) {
                        MonoBadge(text = "Streaming")
                    }
                    if (state.activeModelIsDefault) {
                        MonoBadge(text = "Default")
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Row(
                modifier = Modifier
                    .clickable(onClick = onChangeModel)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Change",
                    style = typography.meta,
                    color = colors.textSecondary,
                )
                Icon(
                    imageVector = Icons.Rounded.ArrowForward,
                    contentDescription = "Change model",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }

        when (state.activeModelStatus) {
            ActiveModelStatus.NOT_DOWNLOADED -> {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Not downloaded yet",
                        style = typography.meta,
                        color = colors.textSecondary,
                    )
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
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
            }

            ActiveModelStatus.DOWNLOADING -> {
                Spacer(Modifier.height(14.dp))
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
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Cancel download",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            ActiveModelStatus.WARMING -> {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                        color = colors.accent,
                        trackColor = colors.surfaceSubtle,
                    )
                    Text(
                        text = "Warming model in memory…",
                        style = typography.meta,
                        color = colors.textSecondary,
                    )
                }
            }

            ActiveModelStatus.FAILED -> {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.border)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.engineError ?: "Failed to load model",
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

            ActiveModelStatus.PREWARMED -> {
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(color = colors.success, size = 6.dp)
                    Text(
                        text = "Pre-warmed in RAM · instant trigger",
                        style = typography.meta,
                        color = colors.success,
                    )
                }
            }

            ActiveModelStatus.READY_IDLE -> {
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(color = colors.success, size = 6.dp)
                    Text(
                        text = "Downloaded · ready to warm",
                        style = typography.meta,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupRow(
    title: String,
    subtitle: String,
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = typography.cardTitle,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = typography.meta,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = actionLabel,
                style = typography.meta,
                color = if (ready) colors.success else colors.accent,
            )
            if (!ready) {
                Icon(
                    imageVector = Icons.Rounded.ArrowForward,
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
    val subtitle = when (selectedMode) {
        OverlayPresentationMode.FULL_SCREEN -> "Liquid blue edge wave"
        OverlayPresentationMode.DYNAMIC_ISLAND ->
            "Astryx pill + native Android 16 / OriginOS Live Updates"
    }
    val needsNotificationPermission =
        selectedMode == OverlayPresentationMode.DYNAMIC_ISLAND && !notificationsReady
    val needsPromotionSettings =
        selectedMode == OverlayPresentationMode.DYNAMIC_ISLAND &&
            notificationsReady &&
            promotionSupported &&
            !liveUpdatesPromoted

    HairlineCard(contentPadding = PaddingValues(14.dp)) {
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
        Spacer(Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = typography.meta,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (needsNotificationPermission || needsPromotionSettings) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.border)
            Spacer(Modifier.height(10.dp))
            val actionTitle = if (needsNotificationPermission) {
                "Enable notifications for Live Updates"
            } else {
                "Allow Live Updates in Android settings"
            }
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
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(color = colors.warning, size = 6.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = actionTitle,
                    style = typography.meta,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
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
                        imageVector = Icons.Rounded.ArrowForward,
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
    val bg = when {
        selected && colors.isDark -> colors.surfaceHover
        selected -> colors.canvas
        else -> Color.Transparent
    }
    val stroke = if (selected) colors.borderStrong else Color.Transparent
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
            color = if (selected) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun KeepPrewarmedRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    HairlineCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCheckedChange(!checked) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Keep Model Pre-warmed",
                    style = typography.cardTitle,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Eliminates cold start when pressing power button",
                    style = typography.meta,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier
                    .scale(0.84f)
                    .semantics { contentDescription = "Keep model pre-warmed" },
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
}

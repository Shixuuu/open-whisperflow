package org.openwhisperflow.app.ui.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

@Composable
fun ModelsScreen(
    state: ModelsUiState,
    onSelectSegment: (ModelsSegment) -> Unit,
    onDownloadCurated: (ModelId) -> Unit,
    onCancelDownload: (ModelId) -> Unit,
    onActivateModel: (ModelId) -> Unit,
    onRemoveModel: (ModelId) -> Unit,
    onHfQueryChange: (String) -> Unit,
    onSelectQuantFilter: (QuantFilter) -> Unit,
    onDownloadHfRepo: (HfRepoItem) -> Unit,
    onLoadMoreHf: () -> Unit,
    onOpenTokenDialog: () -> Unit,
    onDismissTokenDialog: () -> Unit,
    onSaveToken: (String) -> Unit,
    onClearToken: () -> Unit,
    onOpenImportDialog: () -> Unit,
    onDismissImportDialog: () -> Unit,
    onImportFolder: () -> Unit,
    onImportFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography

    Column(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Models",
                    style = typography.screenTitle,
                    color = colors.textPrimary,
                )
                SecondaryPillButton(
                    text = "Import",
                    onClick = onOpenImportDialog,
                    height = 34.dp,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.UploadFile,
                            contentDescription = "Import local model",
                            modifier = Modifier.size(15.dp),
                        )
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
            SegmentedToggle(
                selected = state.selectedSegment,
                onSelect = onSelectSegment,
            )
            Spacer(Modifier.height(16.dp))
        }

        when (state.selectedSegment) {
            ModelsSegment.CURATED -> CuratedList(
                installed = state.installedModels,
                recommended = state.recommendedModels,
                onDownload = onDownloadCurated,
                onCancelDownload = onCancelDownload,
                onActivate = onActivateModel,
                onRemove = onRemoveModel,
            )

            ModelsSegment.HUGGING_FACE -> HuggingFaceList(
                state = state,
                onQueryChange = onHfQueryChange,
                onSelectFilter = onSelectQuantFilter,
                onDownloadRepo = onDownloadHfRepo,
                onCancelDownload = { repoId -> onCancelDownload(ModelId(repoId)) },
                onActivateRepo = { repoId -> onActivateModel(ModelId(repoId)) },
                onLoadMore = onLoadMoreHf,
                onOpenTokenDialog = onOpenTokenDialog,
            )
        }
    }

    if (state.showTokenDialog) {
        HfTokenDialog(
            hasExistingToken = state.hasHfToken,
            onDismiss = onDismissTokenDialog,
            onSave = onSaveToken,
            onClear = onClearToken,
        )
    }

    if (state.showImportDialog) {
        ImportLocalModelDialog(
            isImporting = state.isImporting,
            onDismiss = onDismissImportDialog,
            onSelectFolder = onImportFolder,
            onSelectFiles = onImportFiles,
        )
    }
}

@Composable
private fun SegmentedToggle(
    selected: ModelsSegment,
    onSelect: (ModelsSegment) -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val trackShape = RoundedCornerShape(8.dp)
    val itemShape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(colors.surfaceSubtle)
            .border(1.dp, colors.border, trackShape)
            .padding(3.dp),
    ) {
        ModelsSegment.entries.forEach { segment ->
            val isSelected = segment == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(itemShape)
                    .then(
                        if (isSelected) {
                            Modifier
                                .background(colors.canvas)
                                .border(1.dp, colors.border, itemShape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onSelect(segment) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = segment.label,
                    style = if (isSelected) {
                        WhisperFlowTheme.typography.bodyMedium
                    } else {
                        WhisperFlowTheme.typography.body
                    },
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun CuratedList(
    installed: List<ModelRowItem>,
    recommended: List<ModelRowItem>,
    onDownload: (ModelId) -> Unit,
    onCancelDownload: (ModelId) -> Unit,
    onActivate: (ModelId) -> Unit,
    onRemove: (ModelId) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (installed.isNotEmpty()) {
            item(key = "header_installed") {
                SectionHeader(title = "Ready to Use")
            }
            items(installed, key = { "inst_${it.spec.id.value}" }) { item ->
                CuratedModelCard(
                    item = item,
                    onDownload = { onDownload(item.spec.id) },
                    onCancelDownload = { onCancelDownload(item.spec.id) },
                    onActivate = { onActivate(item.spec.id) },
                    onRemove = { onRemove(item.spec.id) },
                )
            }
            item(key = "spacer_mid") {
                Spacer(Modifier.height(6.dp))
            }
        }

        if (recommended.isNotEmpty()) {
            item(key = "header_recommended") {
                SectionHeader(title = "Recommended")
            }
            items(recommended, key = { "rec_${it.spec.id.value}" }) { item ->
                CuratedModelCard(
                    item = item,
                    onDownload = { onDownload(item.spec.id) },
                    onCancelDownload = { onCancelDownload(item.spec.id) },
                    onActivate = { onActivate(item.spec.id) },
                    onRemove = { onRemove(item.spec.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CuratedModelCard(
    item: ModelRowItem,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onActivate: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val spec = item.spec
    val borderColor = when {
        item.isActive -> colors.accent.copy(alpha = 0.55f)
        spec.recommended -> colors.borderStrong
        else -> colors.border
    }

    HairlineCard(
        borderColor = borderColor,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.isActive) {
                        StatusDot(color = if (item.isPrewarmed) colors.success else colors.accent, size = 6.dp)
                    }
                    Text(
                        text = spec.displayName,
                        style = typography.cardTitle,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (spec.tagline.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = spec.tagline,
                        style = typography.meta,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MonoBadge(
                        text = formatQuantLabel(spec.quantization),
                        highlighted = spec.recommended,
                    )
                    MonoBadge(text = formatByteSize(spec.totalSizeBytes))
                    MonoBadge(
                        text = if (spec.streaming) {
                            "Streaming"
                        } else if (spec.languages.size == 1) {
                            spec.languages.first().uppercase()
                        } else {
                            "${spec.languages.size} langs"
                        },
                    )
                    if (spec.recommended) {
                        MonoBadge(text = "Default", highlighted = true)
                    }
                }
            }

            when (val installed = item.installedState) {
                is InstalledModelState.NotInstalled -> {
                    if (spec.recommended) {
                        PrimaryPillButton(
                            text = "Download",
                            onClick = onDownload,
                            height = 34.dp,
                        )
                    } else {
                        SecondaryPillButton(
                            text = "Download",
                            onClick = onDownload,
                            height = 34.dp,
                        )
                    }
                }

                is InstalledModelState.Ready -> {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (item.isActive) {
                            MonoBadge(text = "Active", highlighted = true)
                        } else {
                            SecondaryPillButton(
                                text = "Use",
                                onClick = onActivate,
                                height = 32.dp,
                                contentColor = colors.accent,
                                borderColor = colors.accent.copy(alpha = 0.45f),
                            )
                        }
                        if (!item.isActive) {
                            IconButton(
                                onClick = onRemove,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Remove ${spec.displayName}",
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                is InstalledModelState.Failed -> {
                    SecondaryPillButton(
                        text = "Retry",
                        onClick = onDownload,
                        height = 32.dp,
                        contentColor = colors.danger,
                        borderColor = colors.danger.copy(alpha = 0.45f),
                    )
                }

                is InstalledModelState.Downloading,
                is InstalledModelState.Extracting,
                -> {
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
        }

        when (val installed = item.installedState) {
            is InstalledModelState.Downloading -> {
                val fraction = if (installed.totalBytes > 0L) {
                    (installed.bytesRead.toFloat() / installed.totalBytes).coerceIn(0f, 1f)
                } else {
                    0f
                }
                Spacer(Modifier.height(10.dp))
                ThinProgressBar(fraction = fraction)
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${formatByteSize(installed.bytesRead)} / ${formatByteSize(installed.totalBytes)}",
                        style = typography.monoMeta,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = "${(fraction * 100f).toInt()}%",
                        style = typography.monoMeta,
                        color = colors.accent,
                    )
                }
            }

            is InstalledModelState.Extracting -> {
                Spacer(Modifier.height(10.dp))
                ThinProgressBar(fraction = installed.progress)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Extracting… ${(installed.progress * 100f).toInt()}%",
                    style = typography.meta,
                    color = colors.textSecondary,
                )
            }

            is InstalledModelState.Failed -> {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = installed.reason,
                    style = typography.meta,
                    color = colors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            else -> Unit
        }
    }
}

@Composable
private fun HuggingFaceList(
    state: ModelsUiState,
    onQueryChange: (String) -> Unit,
    onSelectFilter: (QuantFilter) -> Unit,
    onDownloadRepo: (HfRepoItem) -> Unit,
    onCancelDownload: (String) -> Unit,
    onActivateRepo: (String) -> Unit,
    onLoadMore: () -> Unit,
    onOpenTokenDialog: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val statusNotice = hfStatusLine(state.hfStatus)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "hf_search") {
            HfSearchBar(
                query = state.hfQuery,
                hasToken = state.hasHfToken,
                onQueryChange = onQueryChange,
                onOpenTokenDialog = onOpenTokenDialog,
            )
        }

        item(key = "hf_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuantFilter.entries.forEach { filter ->
                    val selected = filter == state.hfQuantFilter
                    val shape = RoundedCornerShape(4.dp)
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(if (selected) colors.accentSubtle else colors.surface)
                            .border(
                                1.dp,
                                if (selected) colors.accent.copy(alpha = 0.45f) else colors.border,
                                shape,
                            )
                            .clickable { onSelectFilter(filter) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = filter.label,
                            style = typography.badge,
                            color = if (selected) colors.accent else colors.textSecondary,
                        )
                    }
                }
            }
        }

        if (statusNotice != null) {
            item(key = "hf_status") {
                val (text, dotColor) = statusNotice
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.surfaceSubtle)
                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusDot(color = dotColor, size = 6.dp)
                    Text(
                        text = text,
                        style = typography.meta,
                        color = colors.textSecondary,
                    )
                }
            }
        }

        if (state.hfStatus is HfBrowseStatus.Loading && state.hfItems.isEmpty()) {
            item(key = "hf_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                        trackColor = colors.surfaceSubtle,
                    )
                }
            }
        } else if (state.hfItems.isEmpty() && state.hfStatus !is HfBrowseStatus.Loading) {
            item(key = "hf_empty") {
                Text(
                    text = "No matching ONNX ASR models found.",
                    style = typography.body,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        } else {
            items(state.hfItems, key = { it.repoId }) { repo ->
                HfRepoCard(
                    repo = repo,
                    onDownload = { onDownloadRepo(repo) },
                    onCancelDownload = { onCancelDownload(repo.repoId) },
                    onActivate = { onActivateRepo(repo.repoId) },
                )
            }
        }

        if (state.hfHasMore) {
            item(key = "hf_load_more") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SecondaryPillButton(
                        text = if (state.hfIsLoadingMore) "Loading…" else "Load more",
                        onClick = onLoadMore,
                        enabled = !state.hfIsLoadingMore,
                        height = 38.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun HfSearchBar(
    query: String,
    hasToken: Boolean,
    onQueryChange: (String) -> Unit,
    onOpenTokenDialog: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = "Search ASR ONNX models…",
                    style = typography.body,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = typography.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Clear search",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Box {
            IconButton(
                onClick = onOpenTokenDialog,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = "Hugging Face token",
                    tint = if (hasToken) colors.accent else colors.textTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (hasToken) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(colors.success),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HfRepoCard(
    repo: HfRepoItem,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onActivate: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography

    HairlineCard(contentPadding = PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = repo.displayName,
                    style = typography.cardTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = repo.repoId,
                    style = typography.monoMeta,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (repo.isOnnxCompatible) {
                        MonoBadge(
                            text = formatQuantLabel(repo.quantization),
                            highlighted = true,
                        )
                    }
                    if (repo.totalSizeBytes != null && repo.totalSizeBytes > 0L) {
                        MonoBadge(text = formatByteSize(repo.totalSizeBytes))
                    }
                    MonoBadge(text = "${formatDownloads(repo.downloads)} dl")
                    if (!repo.isOnnxCompatible) {
                        MonoBadge(
                            text = repo.unsupportedReason ?: "Unsupported in v1",
                            toneColor = colors.textTertiary,
                        )
                    }
                }
            }

            if (repo.isOnnxCompatible) {
                when (repo.installedState) {
                    is InstalledModelState.NotInstalled -> SecondaryPillButton(
                        text = "Get",
                        onClick = onDownload,
                        height = 32.dp,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = "Download ${repo.displayName}",
                                modifier = Modifier.size(14.dp),
                            )
                        },
                    )

                    is InstalledModelState.Ready -> if (repo.isActive) {
                        MonoBadge(text = "Active", highlighted = true)
                    } else {
                        SecondaryPillButton(
                            text = "Use",
                            onClick = onActivate,
                            height = 32.dp,
                            contentColor = colors.accent,
                            borderColor = colors.accent.copy(alpha = 0.45f),
                        )
                    }

                    is InstalledModelState.Downloading,
                    is InstalledModelState.Extracting,
                    -> IconButton(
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

                    is InstalledModelState.Failed -> SecondaryPillButton(
                        text = "Retry",
                        onClick = onDownload,
                        height = 32.dp,
                        contentColor = colors.danger,
                        borderColor = colors.danger.copy(alpha = 0.45f),
                    )
                }
            }
        }

        val installed = repo.installedState
        if (installed is InstalledModelState.Downloading) {
            val fraction = if (installed.totalBytes > 0L) {
                (installed.bytesRead.toFloat() / installed.totalBytes).coerceIn(0f, 1f)
            } else {
                0f
            }
            Spacer(Modifier.height(10.dp))
            ThinProgressBar(fraction = fraction)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${formatByteSize(installed.bytesRead)} / ${formatByteSize(installed.totalBytes)} · ${(fraction * 100f).toInt()}%",
                style = typography.monoMeta,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun hfStatusLine(status: HfBrowseStatus): Pair<String, androidx.compose.ui.graphics.Color>? {
    val colors = WhisperFlowTheme.colors
    return when (status) {
        HfBrowseStatus.Idle, HfBrowseStatus.Loading -> null
        is HfBrowseStatus.Loaded -> when {
            status.notModified -> "Cached · 304 Not Modified" to colors.success
            status.fromCache -> "Serving cached results" to colors.textTertiary
            else -> null
        }

        is HfBrowseStatus.RateLimited -> {
            val retry = status.retryAfterSeconds?.let { "retrying in ${it}s" } ?: "please wait"
            val tail = if (status.showingCached) " · showing cached results" else ""
            "Rate limited — $retry$tail" to colors.warning
        }

        is HfBrowseStatus.Error -> status.message to colors.danger
    }
}

@Composable
private fun HfTokenDialog(
    hasExistingToken: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    var tokenInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.canvas,
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Hugging Face Token",
                style = typography.cardTitle,
                color = colors.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Optional. Doubles API rate limit and unlocks gated models.",
                    style = typography.meta,
                    color = colors.textSecondary,
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = if (hasExistingToken) "Token saved (enter to replace)" else "hf_…",
                            style = typography.monoMeta,
                            color = colors.textTertiary,
                        )
                    },
                    textStyle = typography.monoMeta.copy(color = colors.textPrimary),
                    visualTransformation = PasswordVisualTransformation(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        cursorColor = colors.accent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(tokenInput.trim()) },
                enabled = tokenInput.isNotBlank(),
            ) {
                Text("Save", color = if (tokenInput.isNotBlank()) colors.accent else colors.textTertiary)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (hasExistingToken) {
                    TextButton(onClick = onClear) {
                        Text("Clear", color = colors.danger)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = colors.textSecondary)
                }
            }
        },
    )
}

@Composable
private fun ImportLocalModelDialog(
    isImporting: Boolean,
    onDismiss: () -> Unit,
    onSelectFolder: () -> Unit,
    onSelectFiles: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography

    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        containerColor = colors.canvas,
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Import Local Model",
                style = typography.cardTitle,
                color = colors.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Select ONNX model files plus tokens.txt. GGUF isn't supported in v1.",
                    style = typography.meta,
                    color = colors.textSecondary,
                )
                ImportOptionRow(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    title = "Select model folder",
                    subtitle = "Imports an entire downloaded repo folder",
                    enabled = !isImporting,
                    onClick = onSelectFolder,
                )
                ImportOptionRow(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.InsertDriveFile,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    title = "Select model files",
                    subtitle = "Pick encoder, decoder, and tokens.txt",
                    enabled = !isImporting,
                    onClick = onSelectFiles,
                )
                if (isImporting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.5.dp,
                            color = colors.accent,
                        )
                        Text(
                            text = "Validating and copying model…",
                            style = typography.meta,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isImporting) {
                Text("Close", color = colors.textSecondary)
            }
        },
    )
}

@Composable
private fun ImportOptionRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = WhisperFlowTheme.colors
    val typography = WhisperFlowTheme.typography
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column {
                Text(
                    text = title,
                    style = typography.bodyMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = subtitle,
                    style = typography.meta,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

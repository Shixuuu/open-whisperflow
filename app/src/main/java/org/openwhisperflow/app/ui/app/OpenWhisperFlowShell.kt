package org.openwhisperflow.app.ui.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

@Composable
fun OpenWhisperFlowShell(
    selectedTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
    homeState: HomeUiState,
    modelsState: ModelsUiState,
    onDownloadActiveModel: () -> Unit,
    onCancelDownload: (ModelId) -> Unit,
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
    onSelectModelsSegment: (ModelsSegment) -> Unit,
    onDownloadCurated: (ModelId) -> Unit,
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
    onDismissSnackbar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WhisperFlowTheme.colors
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(modelsState.snackbarMessage) {
        val msg = modelsState.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
            onDismissSnackbar()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.canvas,
        contentColor = colors.textPrimary,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Surface(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surface,
                    border = BorderStroke(
                        1.dp,
                        if (modelsState.snackbarIsError) colors.danger.copy(alpha = 0.55f) else colors.borderStrong,
                    ),
                    shadowElevation = 0.dp,
                ) {
                    Text(
                        text = data.visuals.message,
                        style = WhisperFlowTheme.typography.meta,
                        color = if (modelsState.snackbarIsError) colors.danger else colors.textPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        },
        bottomBar = {
            QuietBottomBar(
                selectedTab = selectedTab,
                onSelectTab = onSelectTab,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            when (selectedTab) {
                AppTab.HOME -> HomeScreen(
                    state = homeState,
                    onDownloadActiveModel = onDownloadActiveModel,
                    onCancelDownload = {
                        homeState.activeModelId?.let(onCancelDownload)
                    },
                    onChangeModel = { onSelectTab(AppTab.MODELS) },
                    onTryOverlay = onTryOverlay,
                    onRequestMicrophone = onRequestMicrophone,
                    onOpenAssistantSettings = onOpenAssistantSettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onToggleKeepPrewarmed = onToggleKeepPrewarmed,
                    onToggleAutocorrect = onToggleAutocorrect,
                    onSelectOverlayMode = onSelectOverlayMode,
                    onSilenceTimeoutChange = onSilenceTimeoutChange,
                    onRequestNotifications = onRequestNotifications,
                    onOpenLiveUpdateSettings = onOpenLiveUpdateSettings,
                )

                AppTab.MODELS -> ModelsScreen(
                    state = modelsState,
                    onSelectSegment = onSelectModelsSegment,
                    onDownloadCurated = onDownloadCurated,
                    onCancelDownload = onCancelDownload,
                    onActivateModel = onActivateModel,
                    onRemoveModel = onRemoveModel,
                    onHfQueryChange = onHfQueryChange,
                    onSelectQuantFilter = onSelectQuantFilter,
                    onDownloadHfRepo = onDownloadHfRepo,
                    onLoadMoreHf = onLoadMoreHf,
                    onOpenTokenDialog = onOpenTokenDialog,
                    onDismissTokenDialog = onDismissTokenDialog,
                    onSaveToken = onSaveToken,
                    onClearToken = onClearToken,
                    onOpenImportDialog = onOpenImportDialog,
                    onDismissImportDialog = onDismissImportDialog,
                    onImportFolder = onImportFolder,
                    onImportFiles = onImportFiles,
                )
            }
        }
    }
}

package org.openwhisperflow.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.openwhisperflow.app.system.AssistFallbackActivity
import org.openwhisperflow.app.ui.app.MainViewModel
import org.openwhisperflow.app.ui.app.OpenWhisperFlowShell
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme

class MainActivity : ComponentActivity() {

    private var onResumeRefresh: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WhisperFlowTheme {
                val vm: MainViewModel = viewModel(factory = MainViewModel.factory(this))
                onResumeRefresh = vm::refreshSetupStatus

                val selectedTab by vm.selectedTab.collectAsStateWithLifecycle()
                val homeState by vm.homeState.collectAsStateWithLifecycle()
                val modelsState by vm.modelsState.collectAsStateWithLifecycle()

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) {
                    vm.refreshSetupStatus()
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) {
                    vm.refreshSetupStatus()
                }

                val folderPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree(),
                ) { uri ->
                    if (uri != null) {
                        vm.importFromFolder(uri)
                    }
                }

                val filesPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments(),
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        vm.importFromFiles(uris)
                    }
                }

                val setupChecker = appContainer.systemSetupChecker

                OpenWhisperFlowShell(
                    selectedTab = selectedTab,
                    onSelectTab = vm::selectTab,
                    homeState = homeState,
                    modelsState = modelsState,
                    onDownloadActiveModel = vm::downloadActiveModel,
                    onCancelDownload = vm::cancelDownload,
                    onTryOverlay = {
                        startActivity(AssistFallbackActivity.createTestIntent(this))
                    },
                    onRequestMicrophone = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onOpenAssistantSettings = {
                        launchSettingsSafely(
                            primary = setupChecker.createAssistantSettingsIntent(this),
                            fallback = setupChecker.createAppSettingsIntent(this),
                        )
                    },
                    onOpenAccessibilitySettings = {
                        if (!homeState.accessibilityReady) {
                            Toast.makeText(
                                this,
                                "If restricted, open App Info → ⋮ → Allow restricted settings first",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        launchSettingsSafely(
                            primary = setupChecker.createAccessibilitySettingsIntent(),
                            fallback = setupChecker.createAppSettingsIntent(this),
                        )
                    },
                    onToggleKeepPrewarmed = vm::toggleKeepPrewarmed,
                    onToggleAutocorrect = vm::toggleAutocorrect,
                    onSelectOverlayMode = vm::selectOverlayPresentationMode,
                    onSilenceTimeoutChange = vm::setSilenceTimeoutMs,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            launchSettingsSafely(
                                primary = setupChecker.buildLiveUpdateSettingsIntent(this),
                                fallback = setupChecker.createAppSettingsIntent(this),
                            )
                        }
                    },
                    onOpenLiveUpdateSettings = {
                        launchSettingsSafely(
                            primary = setupChecker.buildLiveUpdateSettingsIntent(this),
                            fallback = setupChecker.createAppSettingsIntent(this),
                        )
                    },
                    onSelectModelsSegment = vm::selectModelsSegment,
                    onDownloadCurated = vm::downloadModel,
                    onActivateModel = vm::activateModel,
                    onRemoveModel = vm::removeModel,
                    onHfQueryChange = vm::onHfQueryChange,
                    onSelectQuantFilter = vm::selectQuantFilter,
                    onDownloadHfRepo = vm::downloadHfRepo,
                    onLoadMoreHf = vm::loadMoreHf,
                    onOpenTokenDialog = vm::openTokenDialog,
                    onDismissTokenDialog = vm::dismissTokenDialog,
                    onSaveToken = vm::saveToken,
                    onClearToken = vm::clearToken,
                    onOpenImportDialog = vm::openImportDialog,
                    onDismissImportDialog = vm::dismissImportDialog,
                    onImportFolder = { folderPickerLauncher.launch(null) },
                    onImportFiles = { filesPickerLauncher.launch(arrayOf("*/*")) },
                    onDismissSnackbar = vm::dismissSnackbar,
                )
            }
        }
    }

    private fun launchSettingsSafely(primary: android.content.Intent, fallback: android.content.Intent) {
        try {
            startActivity(primary)
        } catch (_: android.content.ActivityNotFoundException) {
            runCatching { startActivity(fallback) }
        } catch (_: SecurityException) {
            runCatching { startActivity(fallback) }
        }
    }

    override fun onResume() {
        super.onResume()
        appContainer.ensureKeepAliveRunning()
        onResumeRefresh?.invoke()
    }
}

@Composable
fun PlaceholderScreen(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Open WhisperFlow",
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

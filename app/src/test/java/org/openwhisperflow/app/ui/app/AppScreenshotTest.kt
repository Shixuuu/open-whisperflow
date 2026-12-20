package org.openwhisperflow.app.ui.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.Quantization
import org.openwhisperflow.app.ui.theme.WhisperFlowTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class AppScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun captureHomeLight() {
        composeRule.setContent {
            WhisperFlowTheme(darkTheme = false) {
                RenderShell(
                    selectedTab = AppTab.HOME,
                    homeState = sampleHomePrewarmed(),
                    modelsState = sampleModelsCurated(),
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/home_light.png",
        )
    }

    @Test
    fun captureHomeDark() {
        composeRule.setContent {
            WhisperFlowTheme(darkTheme = true) {
                RenderShell(
                    selectedTab = AppTab.HOME,
                    homeState = sampleHomePrewarmed().copy(
                        accessibilityReady = false,
                        assistantReady = true,
                        overlayPresentationMode = OverlayPresentationMode.DYNAMIC_ISLAND,
                        notificationsReady = false,
                    ),
                    modelsState = sampleModelsCurated(),
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/home_dark.png",
        )
    }

    @Test
    fun captureModelsLight() {
        composeRule.setContent {
            WhisperFlowTheme(darkTheme = false) {
                RenderShell(
                    selectedTab = AppTab.MODELS,
                    homeState = sampleHomePrewarmed(),
                    modelsState = sampleModelsCurated(),
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/models_light.png",
        )
    }

    @Test
    fun captureModelsDark() {
        composeRule.setContent {
            WhisperFlowTheme(darkTheme = true) {
                RenderShell(
                    selectedTab = AppTab.MODELS,
                    homeState = sampleHomePrewarmed(),
                    modelsState = sampleModelsHuggingFace(),
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/models_dark.png",
        )
    }

    @androidx.compose.runtime.Composable
    private fun RenderShell(
        selectedTab: AppTab,
        homeState: HomeUiState,
        modelsState: ModelsUiState,
    ) {
        OpenWhisperFlowShell(
            selectedTab = selectedTab,
            onSelectTab = {},
            homeState = homeState,
            modelsState = modelsState,
            onDownloadActiveModel = {},
            onCancelDownload = {},
            onTryOverlay = {},
            onRequestMicrophone = {},
            onOpenAssistantSettings = {},
            onOpenAccessibilitySettings = {},
            onToggleKeepPrewarmed = {},
            onSelectModelsSegment = {},
            onDownloadCurated = {},
            onActivateModel = {},
            onRemoveModel = {},
            onHfQueryChange = {},
            onSelectQuantFilter = {},
            onDownloadHfRepo = {},
            onLoadMoreHf = {},
            onOpenTokenDialog = {},
            onDismissTokenDialog = {},
            onSaveToken = {},
            onClearToken = {},
            onOpenImportDialog = {},
            onDismissImportDialog = {},
            onImportFolder = {},
            onImportFiles = {},
            onDismissSnackbar = {},
        )
    }

    private fun sampleHomePrewarmed() = HomeUiState(
        activeModelId = ModelId("cohere-nano-int8-official"),
        activeModelName = "Cohere Transcribe 2.0 Nano (int8)",
        activeModelQuant = Quantization.INT8,
        activeModelSizeBytes = 954_701_982L,
        activeModelLanguageCount = 14,
        activeModelStreaming = false,
        activeModelIsDefault = true,
        activeModelStatus = ActiveModelStatus.PREWARMED,
        microphoneReady = true,
        assistantReady = true,
        accessibilityReady = true,
        keepPrewarmed = true,
    )

    private fun sampleModelsCurated() = ModelsUiState(
        selectedSegment = ModelsSegment.CURATED,
        installedModels = listOf(
            ModelRowItem(
                spec = cohereInt4Spec,
                installedState = InstalledModelState.Ready("/data/models/cohere-nano-int4", 1_000L),
                isActive = true,
                isPrewarmed = true,
            ),
        ),
        recommendedModels = listOf(
            ModelRowItem(
                spec = cohereInt8Spec,
                installedState = InstalledModelState.Downloading(
                    bytesRead = 401_000_000L,
                    totalBytes = 954_701_982L,
                    speedBps = 22_000_000L,
                ),
            ),
            ModelRowItem(
                spec = zipformerSpec,
                installedState = InstalledModelState.NotInstalled,
            ),
            ModelRowItem(
                spec = moonshineSpec,
                installedState = InstalledModelState.NotInstalled,
            ),
            ModelRowItem(
                spec = senseVoiceSpec,
                installedState = InstalledModelState.NotInstalled,
            ),
        ),
    )

    private fun sampleModelsHuggingFace() = ModelsUiState(
        selectedSegment = ModelsSegment.HUGGING_FACE,
        hfQuery = "whisper onnx",
        hfQuantFilter = QuantFilter.ALL,
        hasHfToken = true,
        hfHasMore = true,
        hfStatus = HfBrowseStatus.RateLimited(
            retryAfterSeconds = 42,
            showingCached = true,
        ),
        hfItems = listOf(
            HfRepoItem(
                repoId = "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4",
                displayName = "sherpa-onnx-cohere-transcribe-2.0-nano-int4",
                downloads = 12_400,
                quantization = Quantization.INT4,
                totalSizeBytes = 479_912_093L,
                installedState = InstalledModelState.Ready("/data/models/cohere", 1_000L),
                isActive = true,
            ),
            HfRepoItem(
                repoId = "csukuangfj/sherpa-onnx-whisper-small.en",
                displayName = "sherpa-onnx-whisper-small.en",
                downloads = 48_900,
                quantization = Quantization.INT8,
                totalSizeBytes = 252_000_000L,
                installedState = InstalledModelState.Downloading(
                    bytesRead = 118_000_000L,
                    totalBytes = 252_000_000L,
                    speedBps = 18_000_000L,
                ),
            ),
            HfRepoItem(
                repoId = "onnx-community/whisper-base.en",
                displayName = "whisper-base.en",
                downloads = 91_200,
                quantization = Quantization.FP16,
                totalSizeBytes = 148_000_000L,
            ),
            HfRepoItem(
                repoId = "ggerganov/whisper.cpp",
                displayName = "whisper.cpp",
                downloads = 214_000,
                quantization = Quantization.UNKNOWN,
                isOnnxCompatible = false,
                unsupportedReason = "Unsupported in v1",
            ),
        ),
    )

    companion object {
        private val cohereInt4Spec = ModelSpec(
            id = ModelId("cohere-nano-int4"),
            displayName = "Cohere Transcribe 2.0 Nano (int4)",
            repoId = "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
            languages = listOf("en", "fr", "de", "it", "es", "pt", "el", "nl", "pl", "zh", "ja", "ko", "vi", "ar"),
            totalSizeBytes = 479_912_093L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = emptyList(),
            tagline = "14 languages · fast int4 with punctuation & ITN",
            recommended = true,
        )

        private val cohereInt8Spec = ModelSpec(
            id = ModelId("cohere-nano-int8-official"),
            displayName = "Cohere Transcribe 2.0 Nano (int8 Official)",
            repoId = "csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT8,
            languages = listOf("en", "fr", "de", "it", "es", "pt", "el", "nl", "pl", "zh", "ja", "ko", "vi", "ar"),
            totalSizeBytes = 954_701_982L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = emptyList(),
            tagline = "Official k2-fsa export · highest accuracy",
            recommended = false,
        )

        private val zipformerSpec = ModelSpec(
            id = ModelId("zipformer-en-20m"),
            displayName = "Zipformer Streaming EN 20M",
            repoId = "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
            engineKind = EngineKind.ONLINE_TRANSDUCER,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = 43_649_301L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = true,
            files = emptyList(),
            tagline = "Ultra-light true streaming English",
            recommended = false,
        )

        private val moonshineSpec = ModelSpec(
            id = ModelId("moonshine-tiny-en"),
            displayName = "Moonshine Tiny EN",
            repoId = "csukuangfj/sherpa-onnx-moonshine-tiny-en-int8",
            engineKind = EngineKind.OFFLINE_MOONSHINE,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = 123_967_539L,
            license = "MIT",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = emptyList(),
            tagline = "Compact English · fast variable-length decode",
            recommended = false,
        )

        private val senseVoiceSpec = ModelSpec(
            id = ModelId("sensevoice-multi"),
            displayName = "SenseVoice Multi",
            repoId = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
            engineKind = EngineKind.OFFLINE_SENSE_VOICE,
            quantization = Quantization.INT8,
            languages = listOf("zh", "en", "ja", "ko", "yue"),
            totalSizeBytes = 239_549_735L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = emptyList(),
            tagline = "Fast East Asian + English with ITN",
            recommended = false,
        )
    }
}

package org.openwhisperflow.app.ui.app

import org.openwhisperflow.app.core.DEFAULT_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.Quantization
import java.util.Locale

enum class AppTab(val label: String) {
    HOME("Home"),
    MODELS("Models"),
}

enum class ModelsSegment(val label: String) {
    CURATED("Curated"),
    HUGGING_FACE("Hugging Face"),
}

enum class QuantFilter(val label: String, val quantization: Quantization?) {
    ALL("All", null),
    INT4("INT4", Quantization.INT4),
    INT8("INT8", Quantization.INT8),
    FP16("FP16", Quantization.FP16),
}

enum class ActiveModelStatus {
    PREWARMED,
    WARMING,
    NOT_DOWNLOADED,
    DOWNLOADING,
    READY_IDLE,
    FAILED,
}

data class HomeUiState(
    val activeModelId: ModelId? = null,
    val activeModelName: String = "Cohere Transcribe 2.0 Nano (int8)",
    val activeModelKind: EngineKind = EngineKind.OFFLINE_COHERE,
    val activeModelQuant: Quantization = Quantization.INT8,
    val activeModelSizeBytes: Long = 954_701_982L,
    val activeModelLanguageCount: Int = 14,
    val activeModelStreaming: Boolean = false,
    val activeModelIsDefault: Boolean = true,
    val activeModelStatus: ActiveModelStatus = ActiveModelStatus.NOT_DOWNLOADED,
    val downloadFraction: Float = 0f,
    val downloadBytesRead: Long = 0L,
    val engineError: String? = null,
    val microphoneReady: Boolean = false,
    val assistantReady: Boolean = false,
    val accessibilityReady: Boolean = false,
    val keepPrewarmed: Boolean = true,
    val autocorrectEnabled: Boolean = true,
    val overlayPresentationMode: OverlayPresentationMode = OverlayPresentationMode.FULL_SCREEN,
    val silenceTimeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS,
    val notificationsReady: Boolean = true,
    val liveUpdatesPromoted: Boolean = false,
    val isLiveUpdatesPromotionSupported: Boolean = false,
)

data class ModelRowItem(
    val spec: ModelSpec,
    val installedState: InstalledModelState = InstalledModelState.NotInstalled,
    val isActive: Boolean = false,
    val isPrewarmed: Boolean = false,
)

data class HfRepoItem(
    val repoId: String,
    val displayName: String,
    val downloads: Int,
    val quantization: Quantization,
    val isOnnxCompatible: Boolean = true,
    val unsupportedReason: String? = null,
    val totalSizeBytes: Long? = null,
    val license: String? = null,
    val installedState: InstalledModelState = InstalledModelState.NotInstalled,
    val isActive: Boolean = false,
)

sealed interface HfBrowseStatus {
    data object Idle : HfBrowseStatus
    data object Loading : HfBrowseStatus
    data class Loaded(val fromCache: Boolean, val notModified: Boolean) : HfBrowseStatus
    data class RateLimited(val retryAfterSeconds: Int?, val showingCached: Boolean) : HfBrowseStatus
    data class Error(val message: String) : HfBrowseStatus
}

data class ModelsUiState(
    val selectedSegment: ModelsSegment = ModelsSegment.CURATED,
    val installedModels: List<ModelRowItem> = emptyList(),
    val recommendedModels: List<ModelRowItem> = emptyList(),
    val hfQuery: String = "",
    val hfQuantFilter: QuantFilter = QuantFilter.ALL,
    val hfItems: List<HfRepoItem> = emptyList(),
    val hfHasMore: Boolean = false,
    val hfIsLoadingMore: Boolean = false,
    val hfStatus: HfBrowseStatus = HfBrowseStatus.Idle,
    val hasHfToken: Boolean = false,
    val showTokenDialog: Boolean = false,
    val showImportDialog: Boolean = false,
    val isImporting: Boolean = false,
    val snackbarMessage: String? = null,
    val snackbarIsError: Boolean = false,
)

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val mb = bytes / 1_000_000.0
    return when {
        mb >= 1000.0 -> String.format(Locale.US, "%.2f GB", mb / 1000.0)
        mb >= 100.0 -> String.format(Locale.US, "%.0f MB", mb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
    }
}

fun formatQuantLabel(quantization: Quantization): String = when (quantization) {
    Quantization.INT4 -> "INT4"
    Quantization.INT8 -> "INT8"
    Quantization.FP16 -> "FP16"
    Quantization.FP32 -> "FP32"
    Quantization.UNKNOWN -> "ONNX"
}

fun formatDownloads(count: Int): String = when {
    count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000.0)
    else -> count.toString()
}

fun formatSilenceSeconds(timeoutMs: Long): String {
    val tenths = ((timeoutMs + 50L) / 100L).toInt()
    return if (tenths % 10 == 0) {
        "${tenths / 10}s"
    } else {
        String.format(Locale.US, "%.1fs", tenths / 10.0)
    }
}

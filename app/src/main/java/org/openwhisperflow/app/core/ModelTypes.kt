package org.openwhisperflow.app.core

@JvmInline
value class ModelId(val value: String)

enum class EngineKind {
    ONLINE_TRANSDUCER,
    OFFLINE_COHERE,
    OFFLINE_MOONSHINE,
    OFFLINE_SENSE_VOICE,
    OFFLINE_WHISPER,
    OFFLINE_PARAKEET,
}

enum class Quantization {
    INT4,
    INT8,
    FP16,
    FP32,
    UNKNOWN,
}

enum class ModelOrigin {
    BUNDLED,
    CURATED_REMOTE,
    HF_BROWSED,
    LOCAL_IMPORT,
}

enum class FileRole {
    TOKENS,
    ENCODER,
    DECODER,
    JOINER,
    MODEL,
    PREPROCESS,
    UNCACHED_DECODE,
    CACHED_DECODE,
    EXTERNAL_DATA,
    OTHER,
}

data class ModelFileSpec(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    val role: FileRole,
)

data class ModelSpec(
    val id: ModelId,
    val displayName: String,
    val repoId: String,
    val engineKind: EngineKind,
    val quantization: Quantization,
    val languages: List<String>,
    val totalSizeBytes: Long,
    val license: String,
    val origin: ModelOrigin,
    val streaming: Boolean,
    val files: List<ModelFileSpec>,
    val tagline: String,
    val recommended: Boolean = false,
)

sealed interface InstalledModelState {
    data object NotInstalled : InstalledModelState

    data class Downloading(
        val bytesRead: Long,
        val totalBytes: Long,
        val speedBps: Long,
    ) : InstalledModelState

    data class Extracting(
        val progress: Float,
    ) : InstalledModelState

    data class Ready(
        val localDirPath: String,
        val installedAtMs: Long,
    ) : InstalledModelState

    data class Failed(
        val reason: String,
        val retryable: Boolean,
    ) : InstalledModelState
}

data class InstalledModel(
    val spec: ModelSpec,
    val state: InstalledModelState,
)

data class ModelDownloadProgress(
    val modelId: ModelId,
    val bytesRead: Long,
    val totalBytes: Long,
    val speedBps: Long = 0L,
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (bytesRead.toFloat() / totalBytes).coerceIn(0f, 1f)
}

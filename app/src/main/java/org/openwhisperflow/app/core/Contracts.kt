package org.openwhisperflow.app.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface AsrEngine {
    val modelId: ModelId
    val kind: EngineKind

    fun startStream()
    fun acceptAudio(samples: FloatArray, sampleRate: Int = AUDIO_SAMPLE_RATE_HZ): String?
    fun finalizeStream(): String
    fun resetStream()
    fun release()
}

interface ModelRepository {
    val curatedModels: StateFlow<List<ModelSpec>>
    val installedStates: StateFlow<Map<ModelId, InstalledModelState>>
    val activeModelId: StateFlow<ModelId?>

    suspend fun loadCatalog(): List<ModelSpec>
    fun download(modelId: ModelId): Flow<ModelDownloadProgress>
    fun cancelDownload(modelId: ModelId)
    suspend fun setActiveModel(modelId: ModelId)
    suspend fun removeModel(modelId: ModelId)
}

data class DeliveryResult(
    val mode: DeliveryMode,
    val message: String? = null,
)

interface TextInjector {
    suspend fun deliver(text: String): DeliveryResult
}

interface TranscriptAutocorrector {
    val isReady: StateFlow<Boolean>

    suspend fun correct(text: String): String
}

interface OverlayBridge {
    val uiState: StateFlow<OverlayUiState>
    val audioMeter: StateFlow<AudioMeter>

    fun onEvent(event: DictationEvent)
    fun beginEditing() {}
    fun updateDraft(text: String) {}
    fun show()
    fun hide()
}

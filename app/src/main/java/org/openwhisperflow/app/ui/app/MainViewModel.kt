package org.openwhisperflow.app.ui.app

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.openwhisperflow.app.AppContainer
import org.openwhisperflow.app.appContainer
import org.openwhisperflow.app.core.DEFAULT_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.Quantization
import org.openwhisperflow.app.models.DefaultModelRepository
import org.openwhisperflow.app.models.HfModelSummary
import org.openwhisperflow.app.models.HfResult
import org.openwhisperflow.app.models.HuggingFaceApiClient
import org.openwhisperflow.app.models.ImportResult
import org.openwhisperflow.app.models.LocalModelImporter
import org.openwhisperflow.app.models.TokenStore
import org.openwhisperflow.app.system.SetupStatus

class MainViewModel(
    private val appContext: Context,
    private val appContainer: AppContainer,
    private val modelRepository: DefaultModelRepository,
    private val hfClient: HuggingFaceApiClient,
    private val importer: LocalModelImporter,
    private val tokenStore: TokenStore,
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _setupStatus = MutableStateFlow(appContainer.systemSetupChecker.check(appContext))
    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

    private val _modelsState = MutableStateFlow(
        ModelsUiState(hasHfToken = tokenStore.getToken() != null),
    )
    val modelsState: StateFlow<ModelsUiState> = _modelsState.asStateFlow()

    private var hfSearchJob: Job? = null
    private var hfNextCursor: String? = null
    private var hfRawSummaries: List<HfModelSummary> = emptyList()
    private val downloadJobs = mutableMapOf<ModelId, Job>()
    private val hfRepoModelIds = mutableMapOf<String, ModelId>()

    init {
        viewModelScope.launch {
            modelRepository.loadCatalog()
        }
        observeAppState()
    }

    private fun observeAppState() {
        viewModelScope.launch {
            combine(
                modelRepository.allKnownModels,
                modelRepository.installedStates,
                modelRepository.activeModelId,
                appContainer.dictationCoordinator.uiState,
                appContainer.keepPrewarmed,
            ) { allModels, installedMap, activeId, overlayState, keepPrewarmed ->
                CombinedSnapshot(
                    models = allModels,
                    installed = installedMap,
                    activeId = activeId,
                    engine = overlayState.engine,
                    keepPrewarmed = keepPrewarmed,
                    overlayPresentationMode = OverlayPresentationMode.FULL_SCREEN,
                )
            }.combine(appContainer.overlayPresentationMode) { snapshot, mode ->
                snapshot.copy(overlayPresentationMode = mode)
            }.combine(appContainer.silenceTimeoutMs) { snapshot, timeoutMs ->
                snapshot.copy(silenceTimeoutMs = timeoutMs)
            }.combine(appContainer.autocorrectEnabled) { snapshot, enabled ->
                snapshot.copy(autocorrectEnabled = enabled)
            }.combine(_setupStatus) { snapshot, setup ->
                snapshot to setup
            }.collect { (snapshot, setup) ->
                updateHomeState(snapshot, setup)
                updateCuratedModels(snapshot)
                updateHfItemStates(snapshot)
            }
        }
    }

    private fun updateHomeState(snapshot: CombinedSnapshot, setup: SetupStatus) {
        val targetSpec = snapshot.activeId?.let { id -> snapshot.models.firstOrNull { it.id == id } }
            ?: modelRepository.recommendedModel
            ?: snapshot.models.firstOrNull()
        val targetInstalled = targetSpec?.let { snapshot.installed[it.id] }
            ?: InstalledModelState.NotInstalled
        val engine = snapshot.engine
        val isEngineForTarget = when (engine) {
            is EngineState.Prewarmed -> engine.modelId == targetSpec?.id
            is EngineState.Warming -> engine.modelId == targetSpec?.id
            is EngineState.Failed -> engine.modelId == targetSpec?.id
            EngineState.Cold -> false
        }

        val status = when {
            targetInstalled is InstalledModelState.Downloading -> ActiveModelStatus.DOWNLOADING
            targetInstalled is InstalledModelState.Extracting -> ActiveModelStatus.WARMING
            isEngineForTarget && engine is EngineState.Prewarmed -> ActiveModelStatus.PREWARMED
            isEngineForTarget && engine is EngineState.Warming -> ActiveModelStatus.WARMING
            isEngineForTarget && engine is EngineState.Failed -> ActiveModelStatus.FAILED
            targetInstalled is InstalledModelState.Failed -> ActiveModelStatus.FAILED
            targetInstalled is InstalledModelState.Ready -> ActiveModelStatus.READY_IDLE
            else -> ActiveModelStatus.NOT_DOWNLOADED
        }

        val fraction = when (targetInstalled) {
            is InstalledModelState.Downloading -> if (targetInstalled.totalBytes > 0L) {
                (targetInstalled.bytesRead.toFloat() / targetInstalled.totalBytes).coerceIn(0f, 1f)
            } else {
                0f
            }
            else -> 0f
        }
        val bytesRead = (targetInstalled as? InstalledModelState.Downloading)?.bytesRead ?: 0L
        val error = when {
            isEngineForTarget && engine is EngineState.Failed -> engine.reason
            targetInstalled is InstalledModelState.Failed -> targetInstalled.reason
            else -> null
        }

        _homeState.value = HomeUiState(
            activeModelId = targetSpec?.id,
            activeModelName = targetSpec?.displayName ?: "Cohere Transcribe 2.0 Nano (int8)",
            activeModelKind = targetSpec?.engineKind ?: EngineKind.OFFLINE_COHERE,
            activeModelQuant = targetSpec?.quantization ?: Quantization.INT8,
            activeModelSizeBytes = targetSpec?.totalSizeBytes ?: 954_701_982L,
            activeModelLanguageCount = targetSpec?.languages?.size ?: 14,
            activeModelStreaming = targetSpec?.streaming ?: false,
            activeModelIsDefault = targetSpec?.recommended ?: true,
            activeModelStatus = status,
            downloadFraction = fraction,
            downloadBytesRead = bytesRead,
            engineError = error,
            microphoneReady = setup.hasMicPermission,
            assistantReady = setup.isDefaultAssistant,
            accessibilityReady = setup.isAccessibilityEnabled,
            keepPrewarmed = snapshot.keepPrewarmed,
            autocorrectEnabled = snapshot.autocorrectEnabled,
            overlayPresentationMode = snapshot.overlayPresentationMode,
            silenceTimeoutMs = snapshot.silenceTimeoutMs,
            notificationsReady = setup.hasNotificationPermission,
            liveUpdatesPromoted = setup.canPostPromotedNotifications,
            isLiveUpdatesPromotionSupported = Build.VERSION.SDK_INT >= 36,
        )
    }

    private fun updateCuratedModels(snapshot: CombinedSnapshot) {
        val prewarmedId = (snapshot.engine as? EngineState.Prewarmed)?.modelId
        val rows = snapshot.models.map { spec ->
            ModelRowItem(
                spec = spec,
                installedState = snapshot.installed[spec.id] ?: InstalledModelState.NotInstalled,
                isActive = spec.id == snapshot.activeId,
                isPrewarmed = spec.id == prewarmedId,
            )
        }
        val installed = rows
            .filter { it.installedState is InstalledModelState.Ready }
            .sortedByDescending { it.isActive }
        val recommended = rows
            .filter { it.installedState !is InstalledModelState.Ready }
            .sortedWith(
                compareByDescending<ModelRowItem> { it.spec.recommended }
                    .thenBy { it.spec.totalSizeBytes },
            )
        _modelsState.update { current ->
            current.copy(
                installedModels = installed,
                recommendedModels = recommended,
            )
        }
    }

    private fun updateHfItemStates(snapshot: CombinedSnapshot) {
        val filtered = mapHfSummaries(
            summaries = hfRawSummaries,
            filter = _modelsState.value.hfQuantFilter,
            installedMap = snapshot.installed,
            activeId = snapshot.activeId,
        )
        _modelsState.update { current -> current.copy(hfItems = filtered) }
    }

    fun refreshSetupStatus() {
        _setupStatus.value = appContainer.systemSetupChecker.check(appContext)
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun selectModelsSegment(segment: ModelsSegment) {
        _modelsState.update { it.copy(selectedSegment = segment) }
        if (segment == ModelsSegment.HUGGING_FACE && hfRawSummaries.isEmpty()) {
            triggerHfBrowse(query = _modelsState.value.hfQuery, debounceMs = 0L)
        }
    }

    fun toggleKeepPrewarmed(enabled: Boolean) {
        appContainer.setKeepPrewarmed(enabled)
    }

    fun selectOverlayPresentationMode(mode: OverlayPresentationMode) {
        appContainer.setOverlayPresentationMode(mode)
    }

    fun setSilenceTimeoutMs(timeoutMs: Long) {
        appContainer.setSilenceTimeoutMs(timeoutMs)
    }

    fun toggleAutocorrect(enabled: Boolean) {
        appContainer.setAutocorrectEnabled(enabled)
    }

    fun downloadActiveModel() {
        val targetId = _homeState.value.activeModelId ?: modelRepository.recommendedModel?.id ?: return
        downloadModel(targetId)
    }

    fun downloadModel(modelId: ModelId) {
        if (modelId == modelRepository.recommendedModel?.id || modelId.value == DEFAULT_COHERE_MODEL_ID) {
            appContainer.ensureCompanionAutocorrectDownloaded()
        }
        if (downloadJobs[modelId]?.isActive == true) return
        val job = viewModelScope.launch {
            modelRepository.download(modelId)
                .catch { error ->
                    showSnackbar(error.message ?: "Download failed", isError = true)
                }
                .collect()
            if (modelRepository.installedStates.value[modelId] is InstalledModelState.Ready) {
                if (modelRepository.activeModelId.value == modelId && appContainer.keepPrewarmed.value) {
                    appContainer.dictationCoordinator.prewarmActiveModel(modelId)
                }
                showSnackbar("Model ready for dictation", isError = false)
            }
        }
        downloadJobs[modelId] = job
    }

    fun cancelDownload(modelId: ModelId) {
        downloadJobs.remove(modelId)?.cancel()
        modelRepository.cancelDownload(modelId)
    }

    fun activateModel(modelId: ModelId) {
        viewModelScope.launch {
            runCatching {
                modelRepository.setActiveModel(modelId)
                if (modelId == modelRepository.recommendedModel?.id || modelId.value == DEFAULT_COHERE_MODEL_ID) {
                    appContainer.ensureCompanionAutocorrectDownloaded()
                }
                if (appContainer.keepPrewarmed.value) {
                    appContainer.dictationCoordinator.prewarmActiveModel(modelId)
                }
            }.onFailure { error ->
                showSnackbar(error.message ?: "Could not activate model", isError = true)
            }
        }
    }

    fun removeModel(modelId: ModelId) {
        viewModelScope.launch {
            runCatching {
                modelRepository.removeModel(modelId)
                showSnackbar("Model removed", isError = false)
            }.onFailure { error ->
                showSnackbar(error.message ?: "Could not remove model", isError = true)
            }
        }
    }

    fun onHfQueryChange(query: String) {
        _modelsState.update { it.copy(hfQuery = query) }
        triggerHfBrowse(query = query, debounceMs = SEARCH_DEBOUNCE_MS)
    }

    fun selectQuantFilter(filter: QuantFilter) {
        val installed = modelRepository.installedStates.value
        val activeId = modelRepository.activeModelId.value
        val items = mapHfSummaries(hfRawSummaries, filter, installed, activeId)
        _modelsState.update { current ->
            current.copy(hfQuantFilter = filter, hfItems = items)
        }
    }

    fun loadMoreHf() {
        val cursor = hfNextCursor ?: return
        if (_modelsState.value.hfIsLoadingMore) return
        viewModelScope.launch {
            _modelsState.update { it.copy(hfIsLoadingMore = true) }
            when (val result = hfClient.browseModels(query = _modelsState.value.hfQuery, cursorUrl = cursor)) {
                is HfResult.Success -> {
                    hfNextCursor = result.data.nextCursorUrl
                    hfRawSummaries = (hfRawSummaries + result.data.items).distinctBy { it.repoId }
                    val items = mapHfSummaries(
                        hfRawSummaries,
                        _modelsState.value.hfQuantFilter,
                        modelRepository.installedStates.value,
                        modelRepository.activeModelId.value,
                    )
                    _modelsState.update {
                        it.copy(
                            hfItems = items,
                            hfHasMore = hfNextCursor != null,
                            hfIsLoadingMore = false,
                            hfStatus = HfBrowseStatus.Loaded(
                                fromCache = result.fromCache,
                                notModified = result.fromCache && !result.isStale,
                            ),
                        )
                    }
                }

                is HfResult.RateLimited -> {
                    _modelsState.update {
                        it.copy(
                            hfIsLoadingMore = false,
                            hfStatus = HfBrowseStatus.RateLimited(
                                retryAfterSeconds = ((result.notice.retryAfterMs + 999L) / 1_000L).toInt(),
                                showingCached = result.staleData != null || hfRawSummaries.isNotEmpty(),
                            ),
                        )
                    }
                }

                is HfResult.Error -> {
                    _modelsState.update {
                        it.copy(
                            hfIsLoadingMore = false,
                            hfStatus = HfBrowseStatus.Error(result.message),
                        )
                    }
                }
            }
        }
    }

    fun downloadHfRepo(repo: HfRepoItem) {
        viewModelScope.launch {
            val summary = hfRawSummaries.firstOrNull { it.repoId == repo.repoId } ?: return@launch
            when (val filesResult = hfClient.listRepoFiles(repo.repoId)) {
                is HfResult.Success -> {
                    val spec = hfClient.buildModelSpec(summary, filesResult.data)
                    if (spec == null) {
                        showSnackbar("Repo is missing required ONNX files or tokens.txt", isError = true)
                        return@launch
                    }
                    hfRepoModelIds[repo.repoId] = spec.id
                    modelRepository.registerRemoteModel(spec)
                    downloadModel(spec.id)
                }

                is HfResult.RateLimited -> {
                    showSnackbar(filesResult.notice.message, isError = true)
                }

                is HfResult.Error -> {
                    showSnackbar(filesResult.message, isError = true)
                }
            }
        }
    }

    fun openTokenDialog() {
        _modelsState.update { it.copy(showTokenDialog = true) }
    }

    fun dismissTokenDialog() {
        _modelsState.update { it.copy(showTokenDialog = false) }
    }

    fun saveToken(token: String) {
        tokenStore.setToken(token)
        _modelsState.update { it.copy(hasHfToken = true, showTokenDialog = false) }
        showSnackbar("Hugging Face token saved", isError = false)
    }

    fun clearToken() {
        tokenStore.clearToken()
        _modelsState.update { it.copy(hasHfToken = false, showTokenDialog = false) }
        showSnackbar("Hugging Face token cleared", isError = false)
    }

    fun openImportDialog() {
        _modelsState.update { it.copy(showImportDialog = true) }
    }

    fun dismissImportDialog() {
        _modelsState.update { it.copy(showImportDialog = false) }
    }

    fun importFromFolder(treeUri: Uri) {
        viewModelScope.launch {
            _modelsState.update { it.copy(isImporting = true) }
            handleImportResult(importer.importFromTreeUri(treeUri))
        }
    }

    fun importFromFiles(uris: List<Uri>) {
        viewModelScope.launch {
            _modelsState.update { it.copy(isImporting = true) }
            handleImportResult(importer.importFromUris(uris))
        }
    }

    fun dismissSnackbar() {
        _modelsState.update { it.copy(snackbarMessage = null, snackbarIsError = false) }
    }

    private suspend fun handleImportResult(result: ImportResult) {
        when (result) {
            is ImportResult.Success -> {
                modelRepository.registerImportedModel(result.spec, result.localDirPath)
                _modelsState.update { it.copy(isImporting = false, showImportDialog = false) }
                showSnackbar("Imported ${result.spec.displayName}", isError = false)
            }

            is ImportResult.NeedsEngineChoice -> {
                _modelsState.update { it.copy(isImporting = false, showImportDialog = false) }
                showSnackbar("Ambiguous ONNX layout — include Zipformer or Parakeet in folder name", isError = true)
            }

            is ImportResult.Error -> {
                _modelsState.update { it.copy(isImporting = false, showImportDialog = false) }
                showSnackbar(result.message, isError = true)
            }
        }
    }

    private fun triggerHfBrowse(query: String, debounceMs: Long) {
        hfSearchJob?.cancel()
        hfSearchJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _modelsState.update { it.copy(hfStatus = HfBrowseStatus.Loading) }
            when (val result = hfClient.browseModels(query = query.ifBlank { null })) {
                is HfResult.Success -> {
                    hfNextCursor = result.data.nextCursorUrl
                    hfRawSummaries = result.data.items
                    val items = mapHfSummaries(
                        hfRawSummaries,
                        _modelsState.value.hfQuantFilter,
                        modelRepository.installedStates.value,
                        modelRepository.activeModelId.value,
                    )
                    _modelsState.update {
                        it.copy(
                            hfItems = items,
                            hfHasMore = hfNextCursor != null,
                            hfStatus = HfBrowseStatus.Loaded(
                                fromCache = result.fromCache,
                                notModified = result.fromCache && !result.isStale,
                            ),
                        )
                    }
                }

                is HfResult.RateLimited -> {
                    val stalePage = result.staleData
                    if (stalePage != null) {
                        hfNextCursor = stalePage.nextCursorUrl
                        hfRawSummaries = stalePage.items
                    }
                    val items = mapHfSummaries(
                        hfRawSummaries,
                        _modelsState.value.hfQuantFilter,
                        modelRepository.installedStates.value,
                        modelRepository.activeModelId.value,
                    )
                    _modelsState.update {
                        it.copy(
                            hfItems = items,
                            hfHasMore = hfNextCursor != null,
                            hfStatus = HfBrowseStatus.RateLimited(
                                retryAfterSeconds = ((result.notice.retryAfterMs + 999L) / 1_000L).toInt(),
                                showingCached = stalePage != null || hfRawSummaries.isNotEmpty(),
                            ),
                        )
                    }
                }

                is HfResult.Error -> {
                    _modelsState.update {
                        it.copy(hfStatus = HfBrowseStatus.Error(result.message))
                    }
                }
            }
        }
    }

    private fun mapHfSummaries(
        summaries: List<HfModelSummary>,
        filter: QuantFilter,
        installedMap: Map<ModelId, InstalledModelState>,
        activeId: ModelId?,
    ): List<HfRepoItem> = summaries.map { summary ->
        val quant = LocalModelImporter.detectQuantization(listOf(summary.repoId) + summary.tags)
        val hasGgufOnly = summary.tags.any { it.equals("gguf", ignoreCase = true) } &&
            summary.tags.none { it.equals("onnx", ignoreCase = true) }
        val knownId = hfRepoModelIds[summary.repoId]
        HfRepoItem(
            repoId = summary.repoId,
            displayName = summary.repoId.substringAfterLast('/'),
            downloads = summary.downloads.toInt().coerceAtLeast(0),
            quantization = quant,
            isOnnxCompatible = !hasGgufOnly,
            unsupportedReason = if (hasGgufOnly) "Unsupported in v1" else null,
            license = summary.tags.firstOrNull { it.startsWith("license:") }
                ?.removePrefix("license:")
                ?.uppercase(Locale.US),
            installedState = knownId?.let { installedMap[it] } ?: InstalledModelState.NotInstalled,
            isActive = knownId != null && knownId == activeId,
        )
    }.filter { item ->
        val wanted = filter.quantization ?: return@filter true
        item.quantization == wanted
    }

    private fun showSnackbar(message: String, isError: Boolean) {
        _modelsState.update {
            it.copy(snackbarMessage = message, snackbarIsError = isError)
        }
    }

    private data class CombinedSnapshot(
        val models: List<ModelSpec>,
        val installed: Map<ModelId, InstalledModelState>,
        val activeId: ModelId?,
        val engine: EngineState,
        val keepPrewarmed: Boolean,
        val overlayPresentationMode: OverlayPresentationMode,
        val silenceTimeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS,
        val autocorrectEnabled: Boolean = true,
    )

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 400L
        private const val DEFAULT_COHERE_MODEL_ID = "cohere-nano-int8-official"

        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val appContext = context.applicationContext
                    val container = appContext.appContainer
                    return MainViewModel(
                        appContext = appContext,
                        appContainer = container,
                        modelRepository = container.modelRepository,
                        hfClient = container.hfClient,
                        importer = container.localModelImporter,
                        tokenStore = container.tokenStore,
                    ) as T
                }
            }
    }
}

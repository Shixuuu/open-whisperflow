package org.openwhisperflow.app.models

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.openwhisperflow.app.BuildConfig
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelDownloadProgress
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelRepository
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.MonotonicClock

class DefaultModelRepository(
    private val context: Context,
    private val downloader: ModelDownloader,
    private val modelsRootDir: File = File(context.filesDir, "models"),
    private val bundledDefaultModel: Boolean = BuildConfig.BUNDLED_DEFAULT_MODEL,
    private val bundledAssetDir: String = BuildConfig.BUNDLED_MODEL_ASSET_DIR,
    private val catalogAssetName: String = CATALOG_ASSET_NAME,
    private val clock: MonotonicClock = MonotonicClock { System.currentTimeMillis() },
) : ModelRepository {
    private val registryFile = File(modelsRootDir, REGISTRY_FILE_NAME)
    private val registryLock = Any()
    private val catalogMutex = Mutex()

    private val _curatedModels = MutableStateFlow<List<ModelSpec>>(emptyList())
    override val curatedModels: StateFlow<List<ModelSpec>> = _curatedModels.asStateFlow()

    private val _allKnownModels = MutableStateFlow<List<ModelSpec>>(emptyList())
    val allKnownModels: StateFlow<List<ModelSpec>> = _allKnownModels.asStateFlow()

    private val _installedStates = MutableStateFlow<Map<ModelId, InstalledModelState>>(emptyMap())
    override val installedStates: StateFlow<Map<ModelId, InstalledModelState>> = _installedStates.asStateFlow()

    private val _activeModelId = MutableStateFlow<ModelId?>(null)
    override val activeModelId: StateFlow<ModelId?> = _activeModelId.asStateFlow()

    private val knownSpecsById = ConcurrentHashMap<ModelId, ModelSpec>()
    private val installedRecords = ConcurrentHashMap<ModelId, RegistryRecordDto>()

    val recommendedModel: ModelSpec?
        get() = _curatedModels.value.firstOrNull { it.recommended }
            ?: _curatedModels.value.firstOrNull { it.id.value == DEFAULT_CURATED_MODEL_ID }
            ?: _curatedModels.value.firstOrNull()

    override suspend fun loadCatalog(): List<ModelSpec> = withContext(Dispatchers.IO) {
        catalogMutex.withLock {
            val loaded = BundledCatalogLoader.loadFromAssets(context.assets, catalogAssetName)
            loaded.forEach { knownSpecsById[it.id] = it }
            _curatedModels.value = loaded
            loadRegistryFromDisk()
            if (bundledDefaultModel) {
                extractBundledDefaultIfNeeded(loaded)
            }
            reconcileActiveModelId()
            refreshExposedLists()
            loaded
        }
    }

    fun registerRemoteModel(spec: ModelSpec) {
        knownSpecsById[spec.id] = spec
        refreshExposedLists()
    }

    suspend fun registerImportedModel(spec: ModelSpec, localDirPath: String) = withContext(Dispatchers.IO) {
        knownSpecsById[spec.id] = spec
        val record = RegistryRecordDto(
            spec = spec.toDto(),
            localDirPath = localDirPath,
            installedAtMs = clock.nowMs(),
        )
        installedRecords[spec.id] = record
        updateInstalledState(spec.id, InstalledModelState.Ready(localDirPath, record.installedAtMs))
        if (_activeModelId.value == null) {
            _activeModelId.value = spec.id
        }
        persistRegistry()
        refreshExposedLists()
    }

    fun getModelSpec(modelId: ModelId): ModelSpec? = knownSpecsById[modelId]

    fun getLocalDir(modelId: ModelId): String? =
        (_installedStates.value[modelId] as? InstalledModelState.Ready)?.localDirPath

    override fun download(modelId: ModelId): Flow<ModelDownloadProgress> {
        val spec = knownSpecsById[modelId]
            ?: error("Unknown model id: ${modelId.value}")
        val targetDir = File(modelsRootDir, modelId.value)
        return downloader.download(spec, targetDir)
            .onStart {
                updateInstalledState(
                    modelId,
                    InstalledModelState.Downloading(0L, spec.totalSizeBytes, 0L),
                )
            }
            .onEach { progress ->
                updateInstalledState(
                    modelId,
                    InstalledModelState.Downloading(
                        bytesRead = progress.bytesRead,
                        totalBytes = progress.totalBytes,
                        speedBps = progress.speedBps,
                    ),
                )
                if (File(targetDir, ModelDownloader.READY_MARKER_FILE).exists()) {
                    val nowMs = clock.nowMs()
                    val record = RegistryRecordDto(
                        spec = spec.toDto(),
                        localDirPath = targetDir.absolutePath,
                        installedAtMs = nowMs,
                    )
                    installedRecords[modelId] = record
                    updateInstalledState(modelId, InstalledModelState.Ready(targetDir.absolutePath, nowMs))
                    if (_activeModelId.value == null) {
                        _activeModelId.value = modelId
                    }
                    persistRegistry()
                    refreshExposedLists()
                }
            }
            .catch { cause ->
                if (cause is CancellationException) {
                    updateInstalledState(modelId, InstalledModelState.NotInstalled)
                    throw cause
                }
                updateInstalledState(
                    modelId,
                    InstalledModelState.Failed(
                        reason = cause.message ?: "Download failed",
                        retryable = true,
                    ),
                )
                throw cause
            }
    }

    override fun cancelDownload(modelId: ModelId) {
        downloader.cancel(modelId)
        if (_installedStates.value[modelId] is InstalledModelState.Downloading) {
            updateInstalledState(modelId, InstalledModelState.NotInstalled)
        }
    }

    override suspend fun setActiveModel(modelId: ModelId) = withContext(Dispatchers.IO) {
        val ready = _installedStates.value[modelId] is InstalledModelState.Ready
        if (!ready) {
            throw IllegalStateException("Model ${modelId.value} is not installed yet")
        }
        _activeModelId.value = modelId
        persistRegistry()
    }

    override suspend fun removeModel(modelId: ModelId) = withContext(Dispatchers.IO) {
        cancelDownload(modelId)
        val record = installedRecords.remove(modelId)
        val dir = record?.localDirPath?.let(::File) ?: File(modelsRootDir, modelId.value)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        updateInstalledState(modelId, InstalledModelState.NotInstalled)
        if (_activeModelId.value == modelId) {
            _activeModelId.value = installedRecords.keys.firstOrNull()
        }
        persistRegistry()
        refreshExposedLists()
    }

    private fun extractBundledDefaultIfNeeded(curated: List<ModelSpec>) {
        val defaultSpec = curated.firstOrNull { it.recommended }
            ?: curated.firstOrNull { it.id.value == DEFAULT_CURATED_MODEL_ID }
            ?: return
        val existingRecord = installedRecords[defaultSpec.id]
        if (existingRecord != null && isDirReady(existingRecord.localDirPath)) {
            return
        }

        val assetNames = runCatching { context.assets.list(bundledAssetDir)?.toList().orEmpty() }
            .getOrDefault(emptyList())
        if (assetNames.isEmpty()) return

        val targetDir = File(modelsRootDir, defaultSpec.id.value)
        targetDir.mkdirs()
        updateInstalledState(defaultSpec.id, InstalledModelState.Extracting(0f))

        try {
            assetNames.forEachIndexed { idx, fileName ->
                val partFile = File(targetDir, "$fileName.part")
                val finalFile = File(targetDir, fileName)
                context.assets.open("$bundledAssetDir/$fileName").use { input ->
                    FileOutputStream(partFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        output.flush()
                    }
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                updateInstalledState(
                    defaultSpec.id,
                    InstalledModelState.Extracting((idx + 1).toFloat() / assetNames.size),
                )
            }
            File(targetDir, ModelDownloader.READY_MARKER_FILE).writeText("ready\n", Charsets.UTF_8)
            val bundledSpec = defaultSpec.copy(origin = ModelOrigin.BUNDLED)
            knownSpecsById[bundledSpec.id] = bundledSpec
            val nowMs = clock.nowMs()
            installedRecords[bundledSpec.id] = RegistryRecordDto(
                spec = bundledSpec.toDto(),
                localDirPath = targetDir.absolutePath,
                installedAtMs = nowMs,
            )
            updateInstalledState(bundledSpec.id, InstalledModelState.Ready(targetDir.absolutePath, nowMs))
            persistRegistry()
        } catch (e: Exception) {
            targetDir.deleteRecursively()
            updateInstalledState(
                defaultSpec.id,
                InstalledModelState.Failed("Failed to extract bundled model: ${e.message}", retryable = true),
            )
        }
    }

    private fun loadRegistryFromDisk() {
        if (!registryFile.exists()) return
        val doc = runCatching {
            ModelHubJson.decodeFromString(
                RegistryDocumentDto.serializer(),
                registryFile.readText(Charsets.UTF_8),
            )
        }.getOrNull() ?: return

        val nextStates = _installedStates.value.toMutableMap()
        var migratedAny = false
        doc.installed.forEach { record ->
            val spec = record.spec.toDomain()
            val unsafeReason = OnnxRuntimeCompatibility.incompatibilityReason(spec)
            if (unsafeReason != null) {
                migratedAny = true
                runCatching { File(record.localDirPath).deleteRecursively() }
                installedRecords.remove(spec.id)
                knownSpecsById.remove(spec.id)
                nextStates.remove(spec.id)
            } else if (isDirReady(record.localDirPath)) {
                val modelId = spec.id
                knownSpecsById.putIfAbsent(modelId, spec)
                installedRecords[modelId] = record
                nextStates[modelId] = InstalledModelState.Ready(record.localDirPath, record.installedAtMs)
            }
        }
        _installedStates.value = nextStates
        val persistedActive = doc.activeModelId?.let(::ModelId)
        if (persistedActive != null && nextStates[persistedActive] is InstalledModelState.Ready) {
            _activeModelId.value = persistedActive
        } else if (persistedActive != null) {
            _activeModelId.value = null
            migratedAny = true
        }
        if (migratedAny) {
            persistRegistry()
        }
    }

    private fun reconcileActiveModelId() {
        val current = _activeModelId.value
        if (current != null && _installedStates.value[current] is InstalledModelState.Ready) return
        val recommendedId = recommendedModel?.id
        _activeModelId.value = when {
            recommendedId != null && _installedStates.value[recommendedId] is InstalledModelState.Ready -> recommendedId
            else -> _installedStates.value.entries
                .firstOrNull { it.value is InstalledModelState.Ready }
                ?.key
        }
    }

    private fun persistRegistry() {
        synchronized(registryLock) {
            modelsRootDir.mkdirs()
            val doc = RegistryDocumentDto(
                version = 1,
                activeModelId = _activeModelId.value?.value,
                installed = installedRecords.values.toList(),
            )
            val tmp = File(modelsRootDir, "$REGISTRY_FILE_NAME.tmp")
            tmp.writeText(ModelHubJson.encodeToString(RegistryDocumentDto.serializer(), doc), Charsets.UTF_8)
            if (!tmp.renameTo(registryFile)) {
                tmp.copyTo(registryFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun updateInstalledState(modelId: ModelId, state: InstalledModelState) {
        _installedStates.value = _installedStates.value.toMutableMap().apply {
            put(modelId, state)
        }
    }

    private fun refreshExposedLists() {
        val curatedIds = _curatedModels.value.map { it.id }.toSet()
        val extras = knownSpecsById.values.filter { it.id !in curatedIds }
        _allKnownModels.value = _curatedModels.value + extras
    }

    private fun isDirReady(path: String): Boolean {
        val dir = File(path)
        return dir.isDirectory && File(dir, ModelDownloader.READY_MARKER_FILE).exists()
    }

    companion object {
        const val REGISTRY_FILE_NAME = "registry.json"
    }
}

package org.openwhisperflow.app

import android.app.Application
import android.content.Context
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.openwhisperflow.app.asr.AudioCaptureController
import org.openwhisperflow.app.asr.SherpaOnnxAsrEngine
import org.openwhisperflow.app.autocorrect.AutocorrectModelCatalog
import org.openwhisperflow.app.autocorrect.ContextualAutocorrectEngine
import org.openwhisperflow.app.core.DEFAULT_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.MAX_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.MIN_SILENCE_TIMEOUT_MS
import org.openwhisperflow.app.core.ModelRepository
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.openwhisperflow.app.core.TextInjector
import org.openwhisperflow.app.models.DefaultModelRepository
import org.openwhisperflow.app.models.EncryptedTokenStore
import org.openwhisperflow.app.models.HuggingFaceApiClient
import org.openwhisperflow.app.models.LocalModelImporter
import org.openwhisperflow.app.models.ModelDownloader
import org.openwhisperflow.app.models.TokenStore
import org.openwhisperflow.app.system.DictationCoordinator
import org.openwhisperflow.app.system.LiveUpdateIslandNotifier
import org.openwhisperflow.app.system.SherpaAsrSessionHost
import org.openwhisperflow.app.system.SherpaAudioCaptureAdapter
import org.openwhisperflow.app.system.SystemSetupChecker
import org.openwhisperflow.app.system.WhisperFlowAccessibilityService
import org.openwhisperflow.app.system.WhisperFlowKeepAliveService

class AppContainer(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val systemSetupChecker = SystemSetupChecker()
    val textInjector: TextInjector = WhisperFlowAccessibilityService.createTextInjector(appContext)

    val tokenStore: TokenStore = EncryptedTokenStore(appContext)
    val hfClient = HuggingFaceApiClient(
        cacheDir = File(appContext.cacheDir, "hf_cache"),
        tokenStore = tokenStore,
    )
    val modelDownloader = ModelDownloader(tokenStore = tokenStore)
    val modelRepository: DefaultModelRepository = DefaultModelRepository(
        context = appContext,
        downloader = modelDownloader,
    )
    val modelRepo: ModelRepository
        get() = modelRepository
    val localModelImporter = LocalModelImporter(appContext)

    private val sharedRingBuffer = FloatRingBuffer()
    val asrEngine = SherpaOnnxAsrEngine()
    val audioCaptureController = AudioCaptureController(ringBuffer = sharedRingBuffer)
    val autocorrectEngine = ContextualAutocorrectEngine(
        activeSpec = AutocorrectModelCatalog.DEFAULT,
    )
    private var companionDownloadJob: Job? = null

    private val _keepPrewarmed = MutableStateFlow(prefs.getBoolean(KEY_KEEP_PREWARMED, true))
    val keepPrewarmed: StateFlow<Boolean> = _keepPrewarmed.asStateFlow()

    private val _autocorrectEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTOCORRECT_ENABLED, true))
    val autocorrectEnabled: StateFlow<Boolean> = _autocorrectEnabled.asStateFlow()

    private val _overlayPresentationMode = MutableStateFlow(readOverlayPresentationMode())
    val overlayPresentationMode: StateFlow<OverlayPresentationMode> = _overlayPresentationMode.asStateFlow()

    private val _silenceTimeoutMs = MutableStateFlow(readSilenceTimeoutMs())
    val silenceTimeoutMs: StateFlow<Long> = _silenceTimeoutMs.asStateFlow()

    val liveUpdateNotifier = LiveUpdateIslandNotifier(context = appContext)

    val dictationCoordinator: DictationCoordinator = DictationCoordinator(
        asrHost = SherpaAsrSessionHost(
            engine = asrEngine,
            modelRepository = modelRepository,
            audioMeter = audioCaptureController.audioMeter,
        ),
        audioCapture = SherpaAudioCaptureAdapter(audioCaptureController),
        textInjector = textInjector,
        ringBuffer = sharedRingBuffer,
        autocorrector = autocorrectEngine,
        isReducedMotion = { readReducedMotion(appContext) },
    )

    init {
        dictationCoordinator.setSilenceTimeoutMs(_silenceTimeoutMs.value)
        dictationCoordinator.setAutocorrectEnabled(_autocorrectEnabled.value)
        appScope.launch {
            modelRepository.loadCatalog()
            modelRepository.activeModelId.collect { activeId ->
                val activeName = activeId?.let { modelRepository.getModelSpec(it)?.displayName }
                    ?: modelRepository.recommendedModel?.displayName
                dictationCoordinator.setActiveModelName(activeName)
                if (_keepPrewarmed.value && activeId != null) {
                    ensureKeepAliveRunning()
                    dictationCoordinator.prewarmActiveModel(activeId)
                }
                if (_autocorrectEnabled.value &&
                    activeId != null &&
                    modelRepository.installedStates.value[activeId] is InstalledModelState.Ready
                ) {
                    ensureCompanionAutocorrectDownloaded()
                }
            }
        }
        appScope.launch(Dispatchers.IO) {
            cleanupLegacyAutocorrectDir()
            if (_autocorrectEnabled.value) {
                val dir = companionAutocorrectDir()
                if (autocorrectEngine.isModelInstalled(dir)) {
                    autocorrectEngine.loadFromDirectory(dir)
                }
            }
        }
        appScope.launch {
            combine(
                dictationCoordinator.uiState,
                _overlayPresentationMode,
            ) { uiState, mode ->
                uiState to mode
            }.collect { (uiState, mode) ->
                liveUpdateNotifier.update(uiState, mode)
            }
        }
    }

    fun ensureCompanionAutocorrectDownloaded() {
        if (!_autocorrectEnabled.value) return
        if (autocorrectEngine.isReady.value) return
        if (companionDownloadJob?.isActive == true) return
        companionDownloadJob = appScope.launch(Dispatchers.IO) {
            runCatching {
                val spec = AutocorrectModelCatalog.DEFAULT.modelSpec
                val targetDir = companionAutocorrectDir()
                if (!autocorrectEngine.isModelInstalled(targetDir)) {
                    if (BuildConfig.BUNDLED_AUTOCORRECT_MODEL) {
                        extractBundledAutocorrectAssets(spec.files.map { it.relativePath }, targetDir)
                    } else {
                        modelDownloader.download(spec, targetDir).collect()
                    }
                }
                if (_autocorrectEnabled.value && autocorrectEngine.isModelInstalled(targetDir)) {
                    autocorrectEngine.loadFromDirectory(targetDir)
                }
            }
        }
    }

    private fun companionAutocorrectDir(): File =
        File(appContext.filesDir, "models/$COMPANION_AUTOCORRECT_DIR_NAME")

    private fun cleanupLegacyAutocorrectDir() {
        val legacyDir = File(appContext.filesDir, "models/$LEGACY_COMPANION_AUTOCORRECT_DIR_NAME")
        if (legacyDir.exists()) {
            runCatching { legacyDir.deleteRecursively() }
        }
    }

    private fun extractBundledAutocorrectAssets(relativePaths: List<String>, targetDir: File) {
        val assetRoot = BuildConfig.BUNDLED_AUTOCORRECT_ASSET_DIR.trimEnd('/')
        for (relativePath in relativePaths) {
            val outFile = File(targetDir, relativePath)
            outFile.parentFile?.mkdirs()
            appContext.assets.open("$assetRoot/$relativePath").use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }

    fun ensureKeepAliveRunning() {
        if (!_keepPrewarmed.value) return
        val activeId = modelRepository.activeModelId.value
            ?: modelRepository.recommendedModel?.id
            ?: return
        if (modelRepository.installedStates.value[activeId] is InstalledModelState.Ready) {
            WhisperFlowKeepAliveService.start(appContext)
        }
    }

    fun setKeepPrewarmed(enabled: Boolean) {
        _keepPrewarmed.value = enabled
        prefs.edit().putBoolean(KEY_KEEP_PREWARMED, enabled).apply()
        if (enabled) {
            ensureKeepAliveRunning()
            val activeId = modelRepository.activeModelId.value ?: modelRepository.recommendedModel?.id
            if (activeId != null) {
                dictationCoordinator.prewarmActiveModel(activeId)
            } else {
                dictationCoordinator.prewarmActiveModel()
            }
        } else {
            WhisperFlowKeepAliveService.stop(appContext)
            dictationCoordinator.evictEngine()
        }
    }

    fun setOverlayPresentationMode(mode: OverlayPresentationMode) {
        _overlayPresentationMode.value = mode
        prefs.edit().putString(KEY_OVERLAY_PRESENTATION_MODE, mode.name).apply()
    }

    fun setSilenceTimeoutMs(timeoutMs: Long) {
        val clamped = timeoutMs.coerceIn(MIN_SILENCE_TIMEOUT_MS, MAX_SILENCE_TIMEOUT_MS)
        _silenceTimeoutMs.value = clamped
        prefs.edit().putLong(KEY_SILENCE_TIMEOUT_MS, clamped).apply()
        dictationCoordinator.setSilenceTimeoutMs(clamped)
    }

    fun setAutocorrectEnabled(enabled: Boolean) {
        _autocorrectEnabled.value = enabled
        prefs.edit().putBoolean(KEY_AUTOCORRECT_ENABLED, enabled).apply()
        dictationCoordinator.setAutocorrectEnabled(enabled)
        if (enabled) {
            ensureCompanionAutocorrectDownloaded()
        } else {
            companionDownloadJob?.cancel()
            companionDownloadJob = null
            appScope.launch(Dispatchers.IO) {
                autocorrectEngine.release()
            }
        }
    }

    private fun readOverlayPresentationMode(): OverlayPresentationMode {
        val raw = prefs.getString(KEY_OVERLAY_PRESENTATION_MODE, null)
        return OverlayPresentationMode.entries.firstOrNull { it.name == raw }
            ?: OverlayPresentationMode.FULL_SCREEN
    }

    private fun readSilenceTimeoutMs(): Long =
        prefs.getLong(KEY_SILENCE_TIMEOUT_MS, DEFAULT_SILENCE_TIMEOUT_MS)
            .coerceIn(MIN_SILENCE_TIMEOUT_MS, MAX_SILENCE_TIMEOUT_MS)

    private fun readReducedMotion(context: Context): Boolean = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    } catch (_: Throwable) {
        false
    }

    companion object {
        private const val PREFS_NAME = "open_whisperflow_prefs"
        private const val KEY_KEEP_PREWARMED = "keep_prewarmed"
        private const val KEY_AUTOCORRECT_ENABLED = "autocorrect_enabled"
        private const val KEY_OVERLAY_PRESENTATION_MODE = "overlay_presentation_mode"
        private const val KEY_SILENCE_TIMEOUT_MS = "silence_timeout_ms"
        const val LEGACY_COMPANION_AUTOCORRECT_DIR_NAME = "coedit-small-gec-int8"
        const val COMPANION_AUTOCORRECT_DIR_NAME = "lfm2.5-350m-q4f16-onnx"
    }
}

class OpenWhisperFlowApp : Application() {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as OpenWhisperFlowApp).appContainer

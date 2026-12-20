package org.openwhisperflow.app

import android.app.Application
import android.content.Context
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.openwhisperflow.app.asr.AudioCaptureController
import org.openwhisperflow.app.asr.SherpaOnnxAsrEngine
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.ModelRepository
import org.openwhisperflow.app.core.TextInjector
import org.openwhisperflow.app.models.DefaultModelRepository
import org.openwhisperflow.app.models.EncryptedTokenStore
import org.openwhisperflow.app.models.HuggingFaceApiClient
import org.openwhisperflow.app.models.LocalModelImporter
import org.openwhisperflow.app.models.ModelDownloader
import org.openwhisperflow.app.models.TokenStore
import org.openwhisperflow.app.system.DictationCoordinator
import org.openwhisperflow.app.system.SherpaAsrSessionHost
import org.openwhisperflow.app.system.SherpaAudioCaptureAdapter
import org.openwhisperflow.app.system.SystemSetupChecker
import org.openwhisperflow.app.system.WhisperFlowAccessibilityService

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

    private val _keepPrewarmed = MutableStateFlow(prefs.getBoolean(KEY_KEEP_PREWARMED, true))
    val keepPrewarmed: StateFlow<Boolean> = _keepPrewarmed.asStateFlow()

    val dictationCoordinator: DictationCoordinator = DictationCoordinator(
        asrHost = SherpaAsrSessionHost(
            engine = asrEngine,
            modelRepository = modelRepository,
            audioMeter = audioCaptureController.audioMeter,
        ),
        audioCapture = SherpaAudioCaptureAdapter(audioCaptureController),
        textInjector = textInjector,
        ringBuffer = sharedRingBuffer,
        isReducedMotion = { readReducedMotion(appContext) },
    )

    init {
        appScope.launch {
            modelRepository.loadCatalog()
            modelRepository.activeModelId.collect { activeId ->
                val activeName = activeId?.let { modelRepository.getModelSpec(it)?.displayName }
                    ?: modelRepository.recommendedModel?.displayName
                dictationCoordinator.setActiveModelName(activeName)
                if (_keepPrewarmed.value && activeId != null) {
                    dictationCoordinator.prewarmActiveModel(activeId)
                }
            }
        }
    }

    fun setKeepPrewarmed(enabled: Boolean) {
        _keepPrewarmed.value = enabled
        prefs.edit().putBoolean(KEY_KEEP_PREWARMED, enabled).apply()
        if (enabled) {
            val activeId = modelRepository.activeModelId.value ?: modelRepository.recommendedModel?.id
            if (activeId != null) {
                dictationCoordinator.prewarmActiveModel(activeId)
            } else {
                dictationCoordinator.prewarmActiveModel()
            }
        } else {
            dictationCoordinator.evictEngine()
        }
    }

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

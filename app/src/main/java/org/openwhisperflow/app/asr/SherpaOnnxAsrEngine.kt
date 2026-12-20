package org.openwhisperflow.app.asr

import android.os.Process
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.AsrEngine
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.InstalledModel
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.MonotonicClock

interface OnlineSessionBackend {
    fun acceptWaveform(samples: FloatArray, sampleRate: Int)
    fun decodeAndGetText(): String
    fun inputFinished()
    fun reset()
    fun release()
}

interface OfflineSessionBackend {
    fun decode(samples: FloatArray, sampleRate: Int): String
    fun release()
}

sealed interface SherpaBackend {
    data class Online(val backend: OnlineSessionBackend) : SherpaBackend
    data class Offline(val backend: OfflineSessionBackend) : SherpaBackend
}

interface SherpaBackendFactory {
    fun createOnline(config: OnlineRecognizerConfig): OnlineSessionBackend
    fun createOffline(config: OfflineRecognizerConfig): OfflineSessionBackend
}

object DefaultSherpaBackendFactory : SherpaBackendFactory {
    override fun createOnline(config: OnlineRecognizerConfig): OnlineSessionBackend {
        val recognizer = OnlineRecognizer(assetManager = null, config = config)
        return object : OnlineSessionBackend {
            private var stream: OnlineStream = recognizer.createStream()

            override fun acceptWaveform(samples: FloatArray, sampleRate: Int) {
                stream.acceptWaveform(samples, sampleRate)
            }

            override fun decodeAndGetText(): String {
                while (recognizer.isReady(stream)) {
                    recognizer.decode(stream)
                }
                return recognizer.getResult(stream).text.trim()
            }

            override fun inputFinished() {
                stream.inputFinished()
            }

            override fun reset() {
                recognizer.reset(stream)
            }

            override fun release() {
                runCatching { stream.release() }
                runCatching { recognizer.release() }
            }
        }
    }

    override fun createOffline(config: OfflineRecognizerConfig): OfflineSessionBackend {
        val recognizer = OfflineRecognizer(assetManager = null, config = config)
        return object : OfflineSessionBackend {
            override fun decode(samples: FloatArray, sampleRate: Int): String {
                val stream = recognizer.createStream()
                return try {
                    stream.acceptWaveform(samples, sampleRate)
                    recognizer.decode(stream)
                    recognizer.getResult(stream).text.trim()
                } finally {
                    runCatching { stream.release() }
                }
            }

            override fun release() {
                runCatching { recognizer.release() }
            }
        }
    }
}

class SherpaOnnxAsrEngine(
    private val clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
    private val backendFactory: SherpaBackendFactory = DefaultSherpaBackendFactory,
    private val decodeIntervalMs: Long? = null,
    private val minDecodeSamples: Int? = null,
    private val maxSegmentSamples: Int? = null,
    private val checkpointPauseMs: Long = SocRuntimeOptimizer.DEFAULT_CHECKPOINT_PAUSE_MS,
    private val numThreads: Int? = null,
    private val requestedProvider: String = SocRuntimeOptimizer.PROVIDER_CPU,
    private val runWarmupInference: Boolean = true,
    private val profileProvider: (EngineKind, org.openwhisperflow.app.core.Quantization, String) -> SocRuntimeProfile =
        { kind, quant, provider -> SocRuntimeOptimizer.detectCurrentProfile(kind, quant, provider) },
) : AsrEngine {
    @Volatile
    private var nativeThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                runnable.run()
            },
            NATIVE_THREAD_NAME,
        ).apply {
            isDaemon = true
            nativeThread = this
        }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val released = AtomicBoolean(false)

    private val _engineState = MutableStateFlow<EngineState>(EngineState.Cold)
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    private val _telemetry = MutableStateFlow(RuntimeTelemetry())
    val telemetry: StateFlow<RuntimeTelemetry> = _telemetry.asStateFlow()

    @Volatile
    private var loadedModelId: ModelId = UNLOADED_MODEL_ID

    @Volatile
    private var loadedKind: EngineKind = EngineKind.OFFLINE_COHERE

    @Volatile
    private var loadedDirPath: String? = null

    @Volatile
    private var activeBackend: SherpaBackend? = null

    @Volatile
    private var windowDecoder: IncrementalWindowDecoder? = null

    @Volatile
    private var lastOnlineText: String = ""

    @Volatile
    private var lastUpdate: WindowedTranscriptUpdate? = null

    override val modelId: ModelId
        get() = loadedModelId

    override val kind: EngineKind
        get() = loadedKind

    val latestWindowUpdate: WindowedTranscriptUpdate?
        get() = lastUpdate

    suspend fun prewarm(model: InstalledModel): Result<EngineState.Prewarmed> =
        withContext(dispatcher) {
            if (released.get()) {
                return@withContext Result.failure(IllegalStateException("ASR engine has been released"))
            }
            val readyState = model.state as? InstalledModelState.Ready
                ?: return@withContext Result.failure(
                    IllegalStateException("Model '${model.spec.displayName}' is not installed"),
                )

            val current = _engineState.value
            if (
                current is EngineState.Prewarmed &&
                current.modelId == model.spec.id &&
                loadedDirPath == readyState.localDirPath &&
                activeBackend != null
            ) {
                return@withContext Result.success(current)
            }

            _engineState.value = EngineState.Warming(model.spec.id)
            releaseBackendLocked()

            val prewarmStartMs = clock.nowMs()
            runCatching {
                val profile = profileProvider(
                    model.spec.engineKind,
                    model.spec.quantization,
                    requestedProvider,
                )
                val threads = numThreads ?: profile.numThreads
                val modelDir = File(readyState.localDirPath)

                var activeProvider = profile.provider
                var usedFallback = false
                val backend = try {
                    createBackendLocked(model, modelDir, threads, activeProvider)
                } catch (primaryError: Throwable) {
                    if (activeProvider != profile.fallbackProvider && primaryError !is ModelValidationException) {
                        usedFallback = true
                        activeProvider = profile.fallbackProvider
                        createBackendLocked(model, modelDir, threads, activeProvider)
                    } else {
                        throw primaryError
                    }
                }

                val warmupInferenceMs = if (runWarmupInference) {
                    runSilentWarmupPass(backend)
                } else {
                    0L
                }

                activeBackend = backend
                loadedModelId = model.spec.id
                loadedKind = model.spec.engineKind
                loadedDirPath = readyState.localDirPath
                windowDecoder = if (backend is SherpaBackend.Offline) {
                    IncrementalWindowDecoder(
                        decodeWindow = { samples -> backend.backend.decode(samples, AUDIO_SAMPLE_RATE_HZ) },
                        clock = clock,
                        decodeIntervalMs = decodeIntervalMs ?: profile.decodeIntervalMs,
                        minDecodeSamples = minDecodeSamples ?: profile.minDecodeSamples,
                        maxSegmentSamples = maxSegmentSamples ?: profile.maxActiveWindowSamples,
                        checkpointPauseMs = checkpointPauseMs,
                    )
                } else {
                    null
                }
                lastOnlineText = ""
                lastUpdate = null

                val prewarmElapsedMs = (clock.nowMs() - prewarmStartMs).coerceAtLeast(0L)
                _telemetry.value = RuntimeTelemetry(
                    socFamily = profile.socFamily,
                    socModel = profile.socModel,
                    provider = activeProvider,
                    usedFallbackProvider = usedFallback,
                    activeThreads = threads,
                    bigCoreCount = profile.topology.performanceCoreCount,
                    isAllBigCore = profile.topology.isAllBigCore,
                    prewarmMs = prewarmElapsedMs,
                    firstInferenceWarmupMs = warmupInferenceMs,
                )

                EngineState.Prewarmed(model.spec.id, model.spec.engineKind).also {
                    _engineState.value = it
                }
            }.onFailure { error ->
                _engineState.value = EngineState.Failed(
                    modelId = model.spec.id,
                    reason = error.message ?: "Failed to load model",
                )
            }
        }

    suspend fun startSession() {
        withContext(dispatcher) {
            startStreamLocked()
        }
    }

    suspend fun acceptAudioAsync(
        samples: FloatArray,
        sampleRate: Int = AUDIO_SAMPLE_RATE_HZ,
        isSpeechActive: Boolean = true,
    ): WindowedTranscriptUpdate? = withContext(dispatcher) {
        acceptAudioLocked(samples, sampleRate, isSpeechActive)
    }

    suspend fun flushFinal(): String = withContext(dispatcher) {
        finalizeStreamLocked()
    }

    suspend fun resetSession() {
        withContext(dispatcher) {
            resetStreamLocked()
        }
    }

    suspend fun evict() {
        withContext(dispatcher) {
            releaseBackendLocked()
            _engineState.value = EngineState.Cold
        }
    }

    override fun startStream() {
        runOnNativeThread { startStreamLocked() }
    }

    override fun acceptAudio(samples: FloatArray, sampleRate: Int): String? =
        runOnNativeThread { acceptAudioLocked(samples, sampleRate, isSpeechActive = true)?.fullText }

    override fun finalizeStream(): String =
        runOnNativeThread { finalizeStreamLocked() }

    override fun resetStream() {
        runOnNativeThread { resetStreamLocked() }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        runBlocking(dispatcher) {
            releaseBackendLocked()
            _engineState.value = EngineState.Cold
        }
        executor.shutdown()
    }

    private fun createBackendLocked(
        model: InstalledModel,
        modelDir: File,
        threads: Int,
        provider: String,
    ): SherpaBackend {
        val resolved = SherpaConfigFactory.build(
            spec = model.spec,
            modelDir = modelDir,
            numThreads = threads,
            provider = provider,
        )
        return when (resolved) {
            is ResolvedSherpaConfig.Online ->
                SherpaBackend.Online(backendFactory.createOnline(resolved.config))
            is ResolvedSherpaConfig.Offline ->
                SherpaBackend.Offline(backendFactory.createOffline(resolved.config))
        }
    }

    private fun runSilentWarmupPass(backend: SherpaBackend): Long {
        val startMs = clock.nowMs()
        val silent = FloatArray(SocRuntimeOptimizer.DEFAULT_WARMUP_AUDIO_SAMPLES)
        when (backend) {
            is SherpaBackend.Online -> {
                backend.backend.acceptWaveform(silent, AUDIO_SAMPLE_RATE_HZ)
                backend.backend.decodeAndGetText()
                backend.backend.reset()
            }
            is SherpaBackend.Offline -> {
                backend.backend.decode(silent, AUDIO_SAMPLE_RATE_HZ)
            }
        }
        return (clock.nowMs() - startMs).coerceAtLeast(0L)
    }

    private fun startStreamLocked() {
        lastOnlineText = ""
        lastUpdate = null
        when (val backend = activeBackend) {
            is SherpaBackend.Online -> backend.backend.reset()
            is SherpaBackend.Offline -> windowDecoder?.start()
            null -> Unit
        }
    }

    private fun acceptAudioLocked(
        samples: FloatArray,
        sampleRate: Int,
        isSpeechActive: Boolean,
    ): WindowedTranscriptUpdate? {
        if (samples.isEmpty()) return null
        return when (val backend = activeBackend) {
            is SherpaBackend.Online -> {
                val startMs = clock.nowMs()
                backend.backend.acceptWaveform(samples, sampleRate)
                val text = backend.backend.decodeAndGetText()
                val elapsedMs = (clock.nowMs() - startMs).coerceAtLeast(0L)
                _telemetry.value = _telemetry.value.copy(lastDecodeMs = elapsedMs)
                if (text.isEmpty() || text == lastOnlineText) {
                    null
                } else {
                    lastOnlineText = text
                    WindowedTranscriptUpdate(
                        committedPrefix = "",
                        partialTail = text,
                        fullText = text,
                    ).also { lastUpdate = it }
                }
            }
            is SherpaBackend.Offline -> {
                val decoder = windowDecoder ?: return null
                val update = decoder.acceptAudio(samples, sampleRate, isSpeechActive)
                _telemetry.value = _telemetry.value.copy(
                    ttftMs = decoder.lastTtftMs ?: _telemetry.value.ttftMs,
                    lastDecodeMs = decoder.lastDecodeMs,
                    ewmaDecodeMs = decoder.ewmaDecodeMs,
                    rtf = decoder.lastRtf,
                    checkpointCount = decoder.checkpointCount,
                )
                update?.also { lastUpdate = it }
            }
            null -> null
        }
    }

    private fun finalizeStreamLocked(): String {
        val result = when (val backend = activeBackend) {
            is SherpaBackend.Online -> {
                backend.backend.inputFinished()
                val text = backend.backend.decodeAndGetText()
                backend.backend.reset()
                text
            }
            is SherpaBackend.Offline -> {
                val decoder = windowDecoder
                val text = decoder?.flushFinal().orEmpty()
                if (decoder != null) {
                    _telemetry.value = _telemetry.value.copy(
                        ttftMs = decoder.lastTtftMs ?: _telemetry.value.ttftMs,
                        lastDecodeMs = decoder.lastDecodeMs,
                        ewmaDecodeMs = decoder.ewmaDecodeMs,
                        rtf = decoder.lastRtf,
                        checkpointCount = decoder.checkpointCount,
                    )
                }
                text
            }
            null -> ""
        }
        lastOnlineText = ""
        lastUpdate = null
        return result
    }

    private fun resetStreamLocked() {
        lastOnlineText = ""
        lastUpdate = null
        when (val backend = activeBackend) {
            is SherpaBackend.Online -> backend.backend.reset()
            is SherpaBackend.Offline -> windowDecoder?.reset()
            null -> Unit
        }
    }

    private fun releaseBackendLocked() {
        val backend = activeBackend
        activeBackend = null
        windowDecoder = null
        loadedDirPath = null
        lastOnlineText = ""
        lastUpdate = null
        when (backend) {
            is SherpaBackend.Online -> backend.backend.release()
            is SherpaBackend.Offline -> backend.backend.release()
            null -> Unit
        }
    }

    private fun <T> runOnNativeThread(block: () -> T): T {
        if (nativeThread === Thread.currentThread()) {
            return block()
        }
        return runBlocking(dispatcher) { block() }
    }

    companion object {
        private const val NATIVE_THREAD_NAME = "asr-native-thread"
        private val UNLOADED_MODEL_ID = ModelId("__unloaded__")
    }
}

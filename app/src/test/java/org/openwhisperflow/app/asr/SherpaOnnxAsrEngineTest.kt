package org.openwhisperflow.app.asr

import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import java.io.File
import java.util.Collections
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.InstalledModel
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.Quantization

class SherpaOnnxAsrEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun prewarmsWithWarmupInferenceStreamsIncrementallyAndResetsWithoutUnloading() = runTest {
        var nowMs = 0L
        var releaseCount = 0
        var createCount = 0
        var warmupCalls = 0
        val threadIds = Collections.synchronizedSet(mutableSetOf<Long>())
        val outputs = ArrayDeque(
            listOf(
                "open whisper",
                "open whisper flow",
                "Open WhisperFlow.",
                "second session",
            ),
        )
        val factory = object : SherpaBackendFactory {
            override fun createOnline(config: OnlineRecognizerConfig): OnlineSessionBackend =
                error("Unexpected online backend")

            override fun createOffline(config: OfflineRecognizerConfig): OfflineSessionBackend {
                createCount++
                threadIds.add(Thread.currentThread().id)
                return object : OfflineSessionBackend {
                    override fun decode(samples: FloatArray, sampleRate: Int): String {
                        threadIds.add(Thread.currentThread().id)
                        if (samples.size == SocRuntimeOptimizer.DEFAULT_WARMUP_AUDIO_SAMPLES && samples.all { it == 0f }) {
                            warmupCalls++
                            nowMs += 25L
                            return ""
                        }
                        nowMs += 40L
                        return outputs.removeFirstOrNull().orEmpty()
                    }

                    override fun release() {
                        releaseCount++
                    }
                }
            }
        }

        val model = createCohereInstalledModel()
        val engine = SherpaOnnxAsrEngine(
            clock = MonotonicClock { nowMs },
            backendFactory = factory,
            decodeIntervalMs = 350L,
            minDecodeSamples = 1_600,
            runWarmupInference = true,
            profileProvider = { kind, quant, req ->
                SocRuntimeOptimizer.detectProfile(
                    socManufacturer = "QTI",
                    socModel = "SM8650",
                    hardware = "qcom",
                    coreMaxFreqsKhz = listOf(2_000_000L, 2_000_000L, 3_000_000L, 3_000_000L, 3_300_000L),
                    engineKind = kind,
                    quantization = quant,
                    requestedProvider = req,
                )
            },
        )

        val warmResult = engine.prewarm(model)
        assertTrue(warmResult.isSuccess)
        assertEquals(EngineState.Prewarmed(model.spec.id, EngineKind.OFFLINE_COHERE), engine.engineState.value)
        assertEquals(1, warmupCalls)
        assertEquals(SocFamily.SNAPDRAGON, engine.telemetry.value.socFamily)
        assertEquals(25L, engine.telemetry.value.firstInferenceWarmupMs)

        val secondWarm = engine.prewarm(model)
        assertTrue(secondWarm.isSuccess)
        assertEquals(1, createCount)

        engine.startSession()
        val first = engine.acceptAudioAsync(FloatArray(4_000) { 0.1f })
        assertEquals("open whisper", first?.fullText)
        assertNotNull(engine.telemetry.value.ttftMs)

        nowMs += 400L
        val second = engine.acceptAudioAsync(FloatArray(4_000) { 0.1f })
        assertEquals("open whisper", second?.committedPrefix)
        assertEquals("flow", second?.partialTail)

        assertEquals("Open WhisperFlow.", engine.flushFinal())
        assertEquals(0, releaseCount)
        assertTrue(engine.engineState.value is EngineState.Prewarmed)

        engine.startSession()
        engine.acceptAudioAsync(FloatArray(1_000) { 0.1f })
        assertEquals("second session", engine.flushFinal())
        assertEquals(1, threadIds.size)

        engine.evict()
        assertEquals(EngineState.Cold, engine.engineState.value)
        assertEquals(1, releaseCount)
        engine.release()
    }

    @Test
    fun fallsBackToCpuWhenPreferredNnapiProviderFailsToInitialize() = runTest {
        val attemptedProviders = mutableListOf<String>()
        val factory = object : SherpaBackendFactory {
            override fun createOnline(config: OnlineRecognizerConfig): OnlineSessionBackend =
                error("Unexpected online backend")

            override fun createOffline(config: OfflineRecognizerConfig): OfflineSessionBackend {
                val provider = config.modelConfig.provider
                attemptedProviders.add(provider)
                if (provider == SocRuntimeOptimizer.PROVIDER_NNAPI) {
                    throw IllegalStateException("NNAPI init failed")
                }
                return object : OfflineSessionBackend {
                    override fun decode(samples: FloatArray, sampleRate: Int): String = ""
                    override fun release() = Unit
                }
            }
        }

        val model = createWhisperInstalledModel()
        val engine = SherpaOnnxAsrEngine(
            backendFactory = factory,
            requestedProvider = SocRuntimeOptimizer.PROVIDER_NNAPI,
            runWarmupInference = false,
            profileProvider = { kind, quant, req ->
                SocRuntimeOptimizer.detectProfile(
                    socManufacturer = "Google",
                    socModel = "Tensor G4",
                    hardware = "zumapro",
                    coreMaxFreqsKhz = listOf(1_950_000L, 1_950_000L, 2_600_000L, 3_100_000L),
                    engineKind = kind,
                    quantization = quant,
                    requestedProvider = req,
                )
            },
        )

        val result = engine.prewarm(model)
        assertTrue(result.isSuccess)
        assertEquals(
            listOf(SocRuntimeOptimizer.PROVIDER_NNAPI, SocRuntimeOptimizer.PROVIDER_CPU),
            attemptedProviders,
        )
        assertEquals(SocRuntimeOptimizer.PROVIDER_CPU, engine.telemetry.value.provider)
        assertTrue(engine.telemetry.value.usedFallbackProvider)
        engine.release()
    }

    @Test
    fun onlineBackendStreamsAndSerializesConcurrentCallsOnSingleThread() = runTest {
        val threadIds = Collections.synchronizedSet(mutableSetOf<Long>())
        var resetCount = 0
        var finished = false
        val factory = object : SherpaBackendFactory {
            override fun createOnline(config: OnlineRecognizerConfig): OnlineSessionBackend =
                object : OnlineSessionBackend {
                    private var acceptedSamples = 0

                    override fun acceptWaveform(samples: FloatArray, sampleRate: Int) {
                        threadIds.add(Thread.currentThread().id)
                        acceptedSamples += samples.size
                    }

                    override fun decodeAndGetText(): String {
                        threadIds.add(Thread.currentThread().id)
                        return if (finished) "hello world." else "hello $acceptedSamples"
                    }

                    override fun inputFinished() {
                        finished = true
                    }

                    override fun reset() {
                        resetCount++
                        acceptedSamples = 0
                        finished = false
                    }

                    override fun release() = Unit
                }

            override fun createOffline(config: OfflineRecognizerConfig): OfflineSessionBackend =
                error("Unexpected offline backend")
        }

        val model = createZipformerInstalledModel()
        val engine = SherpaOnnxAsrEngine(backendFactory = factory, runWarmupInference = false)
        assertTrue(engine.prewarm(model).isSuccess)
        engine.startSession()

        val updates = (1..8).map {
            async { engine.acceptAudioAsync(FloatArray(640)) }
        }.awaitAll()

        assertTrue(updates.any { it != null })
        assertEquals("hello world.", engine.flushFinal())
        assertTrue(resetCount >= 2)
        assertEquals(1, threadIds.size)
        engine.release()
    }

    @Test
    fun prewarmReportsFailedStateWhenModelFilesMissing() = runTest {
        val dir = tempFolder.newFolder("missing-cohere")
        val spec = ModelSpec(
            id = ModelId("broken"),
            displayName = "Broken Cohere",
            repoId = "test/broken",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
            languages = listOf("en"),
            totalSizeBytes = 10L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(ModelFileSpec("encoder.onnx", 10L, role = FileRole.ENCODER)),
            tagline = "broken",
        )
        val engine = SherpaOnnxAsrEngine()
        val result = engine.prewarm(InstalledModel(spec, InstalledModelState.Ready(dir.absolutePath, 0L)))
        assertTrue(result.isFailure)
        assertTrue(engine.engineState.value is EngineState.Failed)
        engine.release()
    }

    private fun createCohereInstalledModel(): InstalledModel {
        val dir = tempFolder.newFolder("cohere-ready")
        val encoder = File(dir, "cohere-encoder.int8.onnx").apply { writeText("enc") }
        val decoder = File(dir, "cohere-decoder.int8.onnx").apply { writeText("dec") }
        val tokens = File(dir, "tokens.txt").apply { writeText("tok") }
        val spec = ModelSpec(
            id = ModelId("cohere-nano-int8-official"),
            displayName = "Cohere Transcribe 2.0 Nano (int8)",
            repoId = "csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = encoder.length() + decoder.length() + tokens.length(),
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec("cohere-encoder.int8.onnx", encoder.length(), role = FileRole.ENCODER),
                ModelFileSpec("cohere-decoder.int8.onnx", decoder.length(), role = FileRole.DECODER),
                ModelFileSpec("tokens.txt", tokens.length(), role = FileRole.TOKENS),
            ),
            tagline = "default",
            recommended = true,
        )
        return InstalledModel(spec, InstalledModelState.Ready(dir.absolutePath, 0L))
    }

    private fun createWhisperInstalledModel(): InstalledModel {
        val dir = tempFolder.newFolder("whisper-ready")
        val encoder = File(dir, "encoder.int8.onnx").apply { writeText("enc") }
        val decoder = File(dir, "decoder.int8.onnx").apply { writeText("dec") }
        val tokens = File(dir, "tokens.txt").apply { writeText("tok") }
        val spec = ModelSpec(
            id = ModelId("whisper-tiny-en"),
            displayName = "Whisper tiny.en",
            repoId = "csukuangfj/sherpa-onnx-whisper-tiny.en",
            engineKind = EngineKind.OFFLINE_WHISPER,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = encoder.length() + decoder.length() + tokens.length(),
            license = "MIT",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec("encoder.int8.onnx", encoder.length(), role = FileRole.ENCODER),
                ModelFileSpec("decoder.int8.onnx", decoder.length(), role = FileRole.DECODER),
                ModelFileSpec("tokens.txt", tokens.length(), role = FileRole.TOKENS),
            ),
            tagline = "whisper",
        )
        return InstalledModel(spec, InstalledModelState.Ready(dir.absolutePath, 0L))
    }

    private fun createZipformerInstalledModel(): InstalledModel {
        val dir = tempFolder.newFolder("zipformer-ready")
        val encoder = File(dir, "encoder.onnx").apply { writeText("enc") }
        val decoder = File(dir, "decoder.onnx").apply { writeText("dec") }
        val joiner = File(dir, "joiner.onnx").apply { writeText("joi") }
        val tokens = File(dir, "tokens.txt").apply { writeText("tok") }
        val spec = ModelSpec(
            id = ModelId("zipformer-en"),
            displayName = "Zipformer EN",
            repoId = "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
            engineKind = EngineKind.ONLINE_TRANSDUCER,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = encoder.length() + decoder.length() + joiner.length() + tokens.length(),
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = true,
            files = listOf(
                ModelFileSpec("encoder.onnx", encoder.length(), role = FileRole.ENCODER),
                ModelFileSpec("decoder.onnx", decoder.length(), role = FileRole.DECODER),
                ModelFileSpec("joiner.onnx", joiner.length(), role = FileRole.JOINER),
                ModelFileSpec("tokens.txt", tokens.length(), role = FileRole.TOKENS),
            ),
            tagline = "streaming",
        )
        return InstalledModel(spec, InstalledModelState.Ready(dir.absolutePath, 0L))
    }
}

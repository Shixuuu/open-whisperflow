package org.openwhisperflow.app.asr

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.models.OnnxRuntimeCompatibility

class ModelValidationException(message: String) : IllegalArgumentException(message)

sealed interface ResolvedSherpaConfig {
    val modelSpec: ModelSpec

    data class Online(
        override val modelSpec: ModelSpec,
        val config: OnlineRecognizerConfig,
    ) : ResolvedSherpaConfig

    data class Offline(
        override val modelSpec: ModelSpec,
        val config: OfflineRecognizerConfig,
    ) : ResolvedSherpaConfig
}

object SherpaConfigFactory {
    val SUPPORTED_COHERE_LANGUAGES: Set<String> = setOf(
        "ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh",
    )

    fun build(
        spec: ModelSpec,
        modelDir: File,
        numThreads: Int = defaultThreadCount(),
        provider: String = SocRuntimeOptimizer.PROVIDER_CPU,
    ): ResolvedSherpaConfig {
        if (!modelDir.exists() || !modelDir.isDirectory) {
            throw ModelValidationException("Model directory not found: ${modelDir.absolutePath}")
        }
        val threads = numThreads.coerceIn(MIN_THREADS, MAX_THREADS)
        val safeProvider = SocRuntimeOptimizer.sanitizeProvider(provider)
        val dirFiles = modelDir.walkTopDown()
            .filter { it.isFile }
            .toList()

        if (dirFiles.isEmpty()) {
            throw ModelValidationException("Model directory is empty: ${modelDir.absolutePath}")
        }

        val unsupported = dirFiles.firstOrNull { file ->
            val lower = file.name.lowercase()
            lower.endsWith(".gguf") || lower.endsWith(".pth") || lower.endsWith(".safetensors")
        }
        if (unsupported != null) {
            throw ModelValidationException(
                "Unsupported model format '${unsupported.name}'. Open WhisperFlow requires sherpa-onnx ONNX files.",
            )
        }

        val specReason = OnnxRuntimeCompatibility.incompatibilityReason(spec)
        if (specReason != null) {
            throw ModelValidationException(specReason)
        }

        verifyDeclaredFiles(spec, modelDir)

        val graphReason = OnnxRuntimeCompatibility.findUnsafeOnnxFile(dirFiles)
        if (graphReason != null) {
            throw ModelValidationException(graphReason)
        }

        return when (spec.engineKind) {
            EngineKind.ONLINE_TRANSDUCER -> buildOnlineTransducer(spec, modelDir, dirFiles, threads, safeProvider)
            EngineKind.OFFLINE_COHERE -> buildOfflineCohere(spec, modelDir, dirFiles, threads, safeProvider)
            EngineKind.OFFLINE_MOONSHINE -> buildOfflineMoonshine(spec, modelDir, dirFiles, threads, safeProvider)
            EngineKind.OFFLINE_SENSE_VOICE -> buildOfflineSenseVoice(spec, modelDir, dirFiles, threads, safeProvider)
            EngineKind.OFFLINE_PARAKEET -> buildOfflineParakeet(spec, modelDir, dirFiles, threads, safeProvider)
            EngineKind.OFFLINE_WHISPER -> buildOfflineWhisper(spec, modelDir, dirFiles, threads, safeProvider)
        }
    }

    private fun buildOnlineTransducer(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Online {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val encoder = requireFile(spec, modelDir, dirFiles, FileRole.ENCODER, "encoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("encoder")
        }
        val decoder = requireFile(spec, modelDir, dirFiles, FileRole.DECODER, "decoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("decoder")
        }
        val joiner = requireFile(spec, modelDir, dirFiles, FileRole.JOINER, "joiner ONNX") {
            it.isOnnx() && it.name.lowercase().contains("joiner")
        }

        val config = OnlineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    joiner = joiner.absolutePath,
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Online(spec, config)
    }

    private fun buildOfflineCohere(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Offline {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val encoder = requireFile(spec, modelDir, dirFiles, FileRole.ENCODER, "Cohere encoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("encoder")
        }
        val decoder = requireFile(spec, modelDir, dirFiles, FileRole.DECODER, "Cohere decoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("decoder")
        }

        val language = resolveCohereLanguage(spec)
        val config = OfflineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OfflineModelConfig(
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    language = language,
                    usePunct = true,
                    useItn = true,
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Offline(spec, config)
    }

    private fun buildOfflineMoonshine(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Offline {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val preprocessor = requireFile(spec, modelDir, dirFiles, FileRole.PREPROCESS, "Moonshine preprocess ONNX") {
            it.isOnnx() && it.name.lowercase().contains("preprocess")
        }
        val encoder = requireFile(spec, modelDir, dirFiles, FileRole.ENCODER, "Moonshine encoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("encode") && !it.name.lowercase().contains("decode")
        }
        val uncachedDecoder = findFile(spec, modelDir, dirFiles, FileRole.UNCACHED_DECODE) {
            it.isOnnx() && it.name.lowercase().contains("uncached")
        }
        val cachedDecoder = findFile(spec, modelDir, dirFiles, FileRole.CACHED_DECODE) {
            it.isOnnx() && it.name.lowercase().contains("cached") && !it.name.lowercase().contains("uncached")
        }
        val mergedDecoder = if (uncachedDecoder == null && cachedDecoder == null) {
            findFile(spec, modelDir, dirFiles, FileRole.DECODER) {
                it.isOnnx() && it.name.lowercase().contains("merged")
            }
        } else {
            null
        }

        if (mergedDecoder == null && (uncachedDecoder == null || cachedDecoder == null)) {
            throw ModelValidationException(
                "Moonshine model requires uncached_decode + cached_decode ONNX files (or a merged decoder ONNX).",
            )
        }

        val config = OfflineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    preprocessor = preprocessor.absolutePath,
                    encoder = encoder.absolutePath,
                    uncachedDecoder = uncachedDecoder?.absolutePath.orEmpty(),
                    cachedDecoder = cachedDecoder?.absolutePath.orEmpty(),
                    mergedDecoder = mergedDecoder?.absolutePath.orEmpty(),
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Offline(spec, config)
    }

    private fun buildOfflineSenseVoice(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Offline {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val model = requireFile(spec, modelDir, dirFiles, FileRole.MODEL, "SenseVoice model ONNX") {
            it.isOnnx()
        }

        val language = resolveLanguage(spec, fallback = "auto")
        val config = OfflineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = model.absolutePath,
                    language = language,
                    useInverseTextNormalization = true,
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Offline(spec, config)
    }

    private fun buildOfflineParakeet(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Offline {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val encoder = requireFile(spec, modelDir, dirFiles, FileRole.ENCODER, "Parakeet encoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("encoder")
        }
        val decoder = requireFile(spec, modelDir, dirFiles, FileRole.DECODER, "Parakeet decoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("decoder")
        }
        val joiner = requireFile(spec, modelDir, dirFiles, FileRole.JOINER, "Parakeet joiner ONNX") {
            it.isOnnx() && it.name.lowercase().contains("joiner")
        }

        val config = OfflineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    joiner = joiner.absolutePath,
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Offline(spec, config)
    }

    private fun buildOfflineWhisper(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        threads: Int,
        provider: String,
    ): ResolvedSherpaConfig.Offline {
        val tokens = requireFile(spec, modelDir, dirFiles, FileRole.TOKENS, "tokens.txt") {
            it.name.lowercase().contains("tokens") && it.name.lowercase().endsWith(".txt")
        }
        val encoder = requireFile(spec, modelDir, dirFiles, FileRole.ENCODER, "Whisper encoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("encoder")
        }
        val decoder = requireFile(spec, modelDir, dirFiles, FileRole.DECODER, "Whisper decoder ONNX") {
            it.isOnnx() && it.name.lowercase().contains("decoder")
        }

        val language = resolveLanguage(spec, fallback = "en")
        val config = OfflineRecognizerConfig(
            featConfig = defaultFeatureConfig(),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    language = language,
                    task = WHISPER_TRANSCRIBE_TASK,
                ),
                tokens = tokens.absolutePath,
                numThreads = threads,
                provider = provider,
            ),
            decodingMethod = GREEDY_SEARCH,
        )
        return ResolvedSherpaConfig.Offline(spec, config)
    }

    private fun verifyDeclaredFiles(spec: ModelSpec, modelDir: File) {
        for (fileSpec in spec.files) {
            val file = File(modelDir, fileSpec.relativePath)
            if (!file.exists() || !file.isFile) {
                throw ModelValidationException(
                    "Missing required model file '${fileSpec.relativePath}' in ${modelDir.absolutePath}",
                )
            }
            if (file.length() <= 0L) {
                throw ModelValidationException(
                    "Model file '${fileSpec.relativePath}' is empty",
                )
            }
        }
    }

    private fun requireFile(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        role: FileRole,
        label: String,
        fallbackMatcher: (File) -> Boolean,
    ): File = findFile(spec, modelDir, dirFiles, role, fallbackMatcher)
        ?: throw ModelValidationException(
            "Missing required $label file for model '${spec.displayName}' in ${modelDir.absolutePath}",
        )

    private fun findFile(
        spec: ModelSpec,
        modelDir: File,
        dirFiles: List<File>,
        role: FileRole,
        fallbackMatcher: (File) -> Boolean,
    ): File? {
        val declared = spec.files.firstOrNull { it.role == role }
        if (declared != null) {
            val candidate = File(modelDir, declared.relativePath)
            if (candidate.exists() && candidate.isFile) {
                return candidate
            }
        }
        val matches = dirFiles.filter(fallbackMatcher)
        return matches.firstOrNull { it.name.lowercase().contains("int4") }
            ?: matches.firstOrNull { it.name.lowercase().contains("int8") }
            ?: matches.firstOrNull()
    }

    private fun resolveCohereLanguage(spec: ModelSpec): String {
        val candidate = spec.languages.firstOrNull()?.trim()?.lowercase()
        return if (candidate != null && candidate in SUPPORTED_COHERE_LANGUAGES) candidate else "en"
    }

    private fun resolveLanguage(spec: ModelSpec, fallback: String): String {
        val candidate = spec.languages.firstOrNull()?.trim()?.lowercase()
        if (candidate.isNullOrEmpty()) return fallback
        return when {
            candidate == "auto" || candidate == "multi" -> "auto"
            spec.engineKind == EngineKind.OFFLINE_SENSE_VOICE && spec.languages.size > 1 -> "auto"
            else -> candidate
        }
    }

    private fun defaultFeatureConfig(): FeatureConfig = FeatureConfig(
        sampleRate = AUDIO_SAMPLE_RATE_HZ,
        featureDim = DEFAULT_FEATURE_DIM,
    )

    private fun File.isOnnx(): Boolean = name.lowercase().endsWith(".onnx")

    fun defaultThreadCount(): Int =
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(MIN_THREADS, MAX_THREADS)

    private const val MIN_THREADS = 1
    private const val MAX_THREADS = 4
    private const val DEFAULT_FEATURE_DIM = 80
    private const val GREEDY_SEARCH = "greedy_search"
    private const val WHISPER_TRANSCRIBE_TASK = "transcribe"
}

package org.openwhisperflow.app.asr

import android.os.Build
import java.io.File
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.Quantization

enum class SocFamily {
    SNAPDRAGON,
    MEDIATEK_DIMENSITY,
    GOOGLE_TENSOR,
    GENERIC_ARM64,
}

data class CpuCluster(
    val maxFreqKhz: Long,
    val coreIndices: List<Int>,
    val isPerformanceTier: Boolean,
)

data class CpuClusterTopology(
    val totalCores: Int,
    val clusters: List<CpuCluster>,
    val performanceCoreCount: Int,
    val primeCoreCount: Int,
    val isAllBigCore: Boolean,
)

data class SocRuntimeProfile(
    val socFamily: SocFamily,
    val socModel: String,
    val provider: String,
    val fallbackProvider: String,
    val numThreads: Int,
    val topology: CpuClusterTopology,
    val supportsNnapi: Boolean,
    val decodeIntervalMs: Long,
    val minDecodeSamples: Int,
    val checkpointPauseMs: Long,
    val maxActiveWindowSamples: Int,
    val reason: String,
)

data class RuntimeTelemetry(
    val socFamily: SocFamily = SocFamily.GENERIC_ARM64,
    val socModel: String = "unknown",
    val provider: String = SocRuntimeOptimizer.PROVIDER_CPU,
    val usedFallbackProvider: Boolean = false,
    val activeThreads: Int = 2,
    val bigCoreCount: Int = 2,
    val isAllBigCore: Boolean = false,
    val prewarmMs: Long = 0L,
    val firstInferenceWarmupMs: Long = 0L,
    val ttftMs: Long? = null,
    val lastDecodeMs: Long = 0L,
    val ewmaDecodeMs: Double = 0.0,
    val rtf: Float = 0f,
    val checkpointCount: Int = 0,
)

object SocRuntimeOptimizer {
    const val PROVIDER_CPU = "cpu"
    const val PROVIDER_NNAPI = "nnapi"
    const val DEFAULT_WARMUP_AUDIO_SAMPLES = AUDIO_SAMPLE_RATE_HZ * 3 / 10
    const val FAST_TTFT_MIN_SAMPLES = AUDIO_SAMPLE_RATE_HZ / 5
    const val DEFAULT_CHECKPOINT_PAUSE_MS = 900L
    const val COHERE_MAX_ACTIVE_WINDOW_SAMPLES = AUDIO_SAMPLE_RATE_HZ * 12
    const val DEFAULT_MAX_ACTIVE_WINDOW_SAMPLES = AUDIO_SAMPLE_RATE_HZ * 20

    val COMPILED_PROVIDERS: Set<String> = setOf(PROVIDER_CPU, PROVIDER_NNAPI)

    private const val MIN_THREADS = 1
    private const val MAX_COHERE_THREADS = 4
    private const val MAX_ALL_BIG_CORE_THREADS = 4
    private const val CLUSTER_TOLERANCE_RATIO = 0.02
    private const val PERF_TIER_FREQ_RATIO = 0.72
    private const val ALL_BIG_CORE_FREQ_RATIO = 0.72
    private val ALL_BIG_CORE_MODEL_HINTS = listOf(
        "mt6989", "mt6991", "mt6897", "mt6899",
        "dimensity 9300", "dimensity 9400", "dimensity 8400",
    )

    fun detectCurrentProfile(
        engineKind: EngineKind,
        quantization: Quantization,
        requestedProvider: String = PROVIDER_CPU,
    ): SocRuntimeProfile {
        val manufacturer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER.orEmpty() else ""
        }.getOrDefault("")
        val model = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        }.getOrDefault("")
        val hardware = runCatching { Build.HARDWARE.orEmpty() }.getOrDefault("")
        val coreFreqs = readCoreMaxFreqsKhz()
        val fallbackCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        return detectProfile(
            socManufacturer = manufacturer,
            socModel = model,
            hardware = hardware,
            coreMaxFreqsKhz = coreFreqs,
            fallbackCoreCount = fallbackCores,
            engineKind = engineKind,
            quantization = quantization,
            requestedProvider = requestedProvider,
        )
    }

    fun detectProfile(
        socManufacturer: String,
        socModel: String,
        hardware: String,
        coreMaxFreqsKhz: List<Long>,
        fallbackCoreCount: Int = 4,
        engineKind: EngineKind = EngineKind.OFFLINE_COHERE,
        quantization: Quantization = Quantization.INT4,
        requestedProvider: String = PROVIDER_CPU,
    ): SocRuntimeProfile {
        val socFamily = classifySoc(socManufacturer, socModel, hardware)
        val normalizedModel = socModel.ifBlank { hardware }.ifBlank { "unknown" }
        val topology = parseTopology(
            coreMaxFreqsKhz = coreMaxFreqsKhz,
            fallbackCoreCount = fallbackCoreCount,
            forceAllBigCore = isAllBigCoreSoc(socModel, hardware),
        )
        val numThreads = selectThreadCount(socFamily, topology, engineKind)
        val provider = resolveProvider(requestedProvider, engineKind, quantization)
        val supportsNnapi = true

        val decodeIntervalMs = when {
            engineKind == EngineKind.OFFLINE_COHERE && socFamily == SocFamily.GOOGLE_TENSOR -> 380L
            engineKind == EngineKind.OFFLINE_COHERE && socFamily == SocFamily.MEDIATEK_DIMENSITY && topology.isAllBigCore -> 320L
            engineKind == EngineKind.OFFLINE_COHERE && socFamily == SocFamily.SNAPDRAGON -> 350L
            engineKind == EngineKind.OFFLINE_COHERE -> 400L
            else -> 350L
        }

        val minDecodeSamples = when (engineKind) {
            EngineKind.OFFLINE_COHERE -> FAST_TTFT_MIN_SAMPLES
            else -> AUDIO_SAMPLE_RATE_HZ / 4
        }

        val maxWindowSamples = when (engineKind) {
            EngineKind.OFFLINE_COHERE -> COHERE_MAX_ACTIVE_WINDOW_SAMPLES
            else -> DEFAULT_MAX_ACTIVE_WINDOW_SAMPLES
        }

        val reason = buildString {
            append(socFamily.name)
            append(" (")
            append(normalizedModel)
            append("): ")
            append(provider)
            append(" provider (ORT 1.28.2 KleidiAI/MatMulNBits), ")
            append(numThreads)
            append(" threads across ")
            append(topology.performanceCoreCount)
            append(if (topology.isAllBigCore) " all-big" else " perf/prime")
            append(" cores of ")
            append(topology.totalCores)
        }

        return SocRuntimeProfile(
            socFamily = socFamily,
            socModel = normalizedModel,
            provider = provider,
            fallbackProvider = PROVIDER_CPU,
            numThreads = numThreads,
            topology = topology,
            supportsNnapi = supportsNnapi,
            decodeIntervalMs = decodeIntervalMs,
            minDecodeSamples = minDecodeSamples,
            checkpointPauseMs = DEFAULT_CHECKPOINT_PAUSE_MS,
            maxActiveWindowSamples = maxWindowSamples,
            reason = reason,
        )
    }

    fun classifySoc(
        socManufacturer: String,
        socModel: String,
        hardware: String,
    ): SocFamily {
        val combined = "$socManufacturer $socModel $hardware".lowercase()
        return when {
            "qualcomm" in combined ||
                "qti" in combined ||
                "snapdragon" in combined ||
                "qcom" in combined ||
                Regex("\\bsm\\d{4}\\b").containsMatchIn(combined) ||
                "pineapple" in combined ||
                "kalama" in combined ||
                "sun" in combined -> SocFamily.SNAPDRAGON

            "mediatek" in combined ||
                "dimensity" in combined ||
                Regex("\\bmt6[89]\\d{2}\\b").containsMatchIn(combined) ||
                Regex("\\bmt\\d{4}\\b").containsMatchIn(combined) -> SocFamily.MEDIATEK_DIMENSITY

            "google" in combined ||
                "tensor" in combined ||
                "gs101" in combined ||
                "gs201" in combined ||
                "zuma" in combined ||
                "zumapro" in combined ||
                "laguna" in combined -> SocFamily.GOOGLE_TENSOR

            else -> SocFamily.GENERIC_ARM64
        }
    }

    fun isAllBigCoreSoc(socModel: String, hardware: String): Boolean {
        val combined = "$socModel $hardware".lowercase()
        return ALL_BIG_CORE_MODEL_HINTS.any { it in combined }
    }

    fun parseTopology(
        coreMaxFreqsKhz: List<Long>,
        fallbackCoreCount: Int = 4,
        forceAllBigCore: Boolean = false,
    ): CpuClusterTopology {
        val validEntries = coreMaxFreqsKhz
            .mapIndexed { index, freq -> index to freq }
            .filter { it.second > 0L }

        if (validEntries.isEmpty()) {
            val safeTotal = fallbackCoreCount.coerceAtLeast(1)
            val perfCount = (safeTotal / 2).coerceIn(1, safeTotal)
            return CpuClusterTopology(
                totalCores = safeTotal,
                clusters = listOf(
                    CpuCluster(
                        maxFreqKhz = 0L,
                        coreIndices = (0 until safeTotal).toList(),
                        isPerformanceTier = true,
                    ),
                ),
                performanceCoreCount = perfCount,
                primeCoreCount = 1,
                isAllBigCore = false,
            )
        }

        val sortedByFreqDesc = validEntries.sortedByDescending { it.second }
        val grouped = mutableListOf<MutableList<Pair<Int, Long>>>()
        for (entry in sortedByFreqDesc) {
            val existing = grouped.firstOrNull { group ->
                val anchor = group.first().second
                val diff = kotlin.math.abs(anchor - entry.second).toDouble()
                anchor > 0L && diff / anchor.toDouble() <= CLUSTER_TOLERANCE_RATIO
            }
            if (existing != null) {
                existing.add(entry)
            } else {
                grouped.add(mutableListOf(entry))
            }
        }

        val maxFreq = sortedByFreqDesc.first().second
        val minFreq = sortedByFreqDesc.last().second
        val isAllBigCore = forceAllBigCore || (
            validEntries.size >= 4 &&
                minFreq.toDouble() / maxFreq.toDouble() >= ALL_BIG_CORE_FREQ_RATIO
            )

        val clusters = grouped.map { group ->
            val clusterFreq = group.maxOf { it.second }
            val isPerf = isAllBigCore || clusterFreq.toDouble() / maxFreq.toDouble() >= PERF_TIER_FREQ_RATIO
            CpuCluster(
                maxFreqKhz = clusterFreq,
                coreIndices = group.map { it.first }.sorted(),
                isPerformanceTier = isPerf,
            )
        }

        val perfCoreCount = clusters
            .filter { it.isPerformanceTier }
            .sumOf { it.coreIndices.size }
            .coerceAtLeast(1)
        val primeCoreCount = clusters.first().coreIndices.size

        return CpuClusterTopology(
            totalCores = validEntries.size,
            clusters = clusters,
            performanceCoreCount = perfCoreCount,
            primeCoreCount = primeCoreCount,
            isAllBigCore = isAllBigCore,
        )
    }

    fun selectThreadCount(
        socFamily: SocFamily,
        topology: CpuClusterTopology,
        engineKind: EngineKind,
    ): Int {
        val perf = topology.performanceCoreCount.coerceAtLeast(MIN_THREADS)
        val cap = when {
            socFamily == SocFamily.MEDIATEK_DIMENSITY && topology.isAllBigCore -> MAX_ALL_BIG_CORE_THREADS
            engineKind == EngineKind.OFFLINE_COHERE -> MAX_COHERE_THREADS
            else -> MAX_COHERE_THREADS
        }
        return when (socFamily) {
            SocFamily.SNAPDRAGON -> perf.coerceIn(MIN_THREADS, cap)
            SocFamily.MEDIATEK_DIMENSITY -> perf.coerceIn(MIN_THREADS, cap)
            SocFamily.GOOGLE_TENSOR -> perf.coerceIn(MIN_THREADS, cap)
            SocFamily.GENERIC_ARM64 -> perf.coerceIn(MIN_THREADS, cap)
        }
    }

    fun sanitizeProvider(requestedProvider: String): String {
        val normalized = requestedProvider.trim().lowercase()
        return if (normalized in COMPILED_PROVIDERS) normalized else PROVIDER_CPU
    }

    fun resolveProvider(
        requestedProvider: String,
        engineKind: EngineKind,
        quantization: Quantization,
    ): String {
        val sanitized = sanitizeProvider(requestedProvider)
        if (sanitized == PROVIDER_CPU) return PROVIDER_CPU
        if (engineKind == EngineKind.OFFLINE_COHERE || quantization == Quantization.INT4) {
            return PROVIDER_CPU
        }
        return sanitized
    }

    fun readCoreMaxFreqsKhz(cpuDir: File = File("/sys/devices/system/cpu")): List<Long> =
        runCatching {
            val entries = cpuDir.listFiles { file ->
                file.isDirectory && Regex("^cpu\\d+$").matches(file.name)
            } ?: return@runCatching emptyList()

            entries
                .sortedBy { it.name.removePrefix("cpu").toInt() }
                .map { dir ->
                    val freqFile = File(dir, "cpufreq/cpuinfo_max_freq")
                    if (freqFile.canRead()) {
                        freqFile.readText().trim().toLongOrNull() ?: 0L
                    } else {
                        0L
                    }
                }
                .filter { it > 0L }
        }.getOrDefault(emptyList())
}

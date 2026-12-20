package org.openwhisperflow.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.Quantization

class SocRuntimeOptimizerTest {
    @Test
    fun detectsSnapdragonHybridBigLittleAndExcludesLittleCores() {
        val freqs = listOf(
            2_016_000L, 2_016_000L,
            2_956_800L, 2_956_800L, 3_148_800L, 3_148_800L, 3_148_800L,
            3_302_400L,
        )
        val profile = SocRuntimeOptimizer.detectProfile(
            socManufacturer = "QTI",
            socModel = "SM8650",
            hardware = "qcom",
            coreMaxFreqsKhz = freqs,
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
        )

        assertEquals(SocFamily.SNAPDRAGON, profile.socFamily)
        assertEquals(SocRuntimeOptimizer.PROVIDER_CPU, profile.provider)
        assertFalse(profile.topology.isAllBigCore)
        assertEquals(6, profile.topology.performanceCoreCount)
        assertEquals(4, profile.numThreads)
        assertEquals(350L, profile.decodeIntervalMs)
        assertEquals(SocRuntimeOptimizer.FAST_TTFT_MIN_SAMPLES, profile.minDecodeSamples)
    }

    @Test
    fun detectsMediaTekDimensityAllBigCoreTopology() {
        val freqs = listOf(
            2_400_000L, 2_400_000L, 2_400_000L, 2_400_000L,
            3_300_000L, 3_300_000L, 3_300_000L,
            3_630_000L,
        )
        val profile = SocRuntimeOptimizer.detectProfile(
            socManufacturer = "Mediatek",
            socModel = "MT6991",
            hardware = "mt6991",
            coreMaxFreqsKhz = freqs,
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
        )

        assertEquals(SocFamily.MEDIATEK_DIMENSITY, profile.socFamily)
        assertTrue(profile.topology.isAllBigCore)
        assertEquals(8, profile.topology.performanceCoreCount)
        assertEquals(4, profile.numThreads)
        assertEquals(320L, profile.decodeIntervalMs)
    }

    @Test
    fun detectsMediaTekDimensityHybridTopology() {
        val freqs = listOf(
            2_000_000L, 2_000_000L, 2_000_000L, 2_000_000L,
            2_850_000L, 2_850_000L, 2_850_000L,
            3_050_000L,
        )
        val profile = SocRuntimeOptimizer.detectProfile(
            socManufacturer = "MediaTek",
            socModel = "Dimensity 9000",
            hardware = "mt6983",
            coreMaxFreqsKhz = freqs,
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT8,
        )

        assertEquals(SocFamily.MEDIATEK_DIMENSITY, profile.socFamily)
        assertFalse(profile.topology.isAllBigCore)
        assertEquals(4, profile.topology.performanceCoreCount)
        assertEquals(4, profile.numThreads)
    }

    @Test
    fun detectsGoogleTensorAndConservativeDecodeCadence() {
        val freqs = listOf(
            1_950_000L, 1_950_000L, 1_950_000L, 1_950_000L,
            2_600_000L, 2_600_000L, 2_600_000L,
            3_100_000L,
        )
        val profile = SocRuntimeOptimizer.detectProfile(
            socManufacturer = "Google",
            socModel = "Tensor G4",
            hardware = "zumapro",
            coreMaxFreqsKhz = freqs,
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
        )

        assertEquals(SocFamily.GOOGLE_TENSOR, profile.socFamily)
        assertEquals(4, profile.topology.performanceCoreCount)
        assertEquals(4, profile.numThreads)
        assertEquals(380L, profile.decodeIntervalMs)
    }

    @Test
    fun handlesGenericArm64AndFallbackWhenSysfsEmpty() {
        val profile = SocRuntimeOptimizer.detectProfile(
            socManufacturer = "ARM",
            socModel = "Generic",
            hardware = "ranchu",
            coreMaxFreqsKhz = emptyList(),
            fallbackCoreCount = 6,
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
        )

        assertEquals(SocFamily.GENERIC_ARM64, profile.socFamily)
        assertEquals(6, profile.topology.totalCores)
        assertEquals(3, profile.numThreads)
        assertEquals(SocRuntimeOptimizer.PROVIDER_CPU, profile.provider)
    }

    @Test
    fun sanitizesUncompiledProvidersAndKeepsCohereInt4OnCpu() {
        assertEquals(SocRuntimeOptimizer.PROVIDER_CPU, SocRuntimeOptimizer.sanitizeProvider("xnnpack"))
        assertEquals(SocRuntimeOptimizer.PROVIDER_CPU, SocRuntimeOptimizer.sanitizeProvider("qnn"))
        assertEquals(SocRuntimeOptimizer.PROVIDER_NNAPI, SocRuntimeOptimizer.sanitizeProvider("nnapi"))
        assertEquals(
            SocRuntimeOptimizer.PROVIDER_CPU,
            SocRuntimeOptimizer.resolveProvider("nnapi", EngineKind.OFFLINE_COHERE, Quantization.INT4),
        )
        assertEquals(
            SocRuntimeOptimizer.PROVIDER_NNAPI,
            SocRuntimeOptimizer.resolveProvider("nnapi", EngineKind.OFFLINE_WHISPER, Quantization.INT8),
        )
    }
}

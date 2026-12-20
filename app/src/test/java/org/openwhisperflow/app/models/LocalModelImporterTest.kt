package org.openwhisperflow.app.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.Quantization

class LocalModelImporterTest {
    @Test
    fun rejectsCohereInt4ExternalDataAndKnownCrashingRepos() {
        val int4Ext = LocalModelImporter.inspectFiles(
            fileNames = listOf("encoder.onnx", "encoder.onnx.data", "decoder.onnx", "decoder.onnx.data", "tokens.txt"),
            dirNameHint = "sherpa-onnx-cohere-transcribe-2.0-nano-int4",
        )
        assertTrue(int4Ext is ModelInspectionResult.Unsupported)

        val sporerInt8 = LocalModelImporter.inspectFiles(
            fileNames = listOf("encoder.onnx", "encoder.onnx.data", "decoder.onnx", "decoder.onnx.data", "tokens.txt"),
            dirNameHint = "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
        )
        assertTrue(sporerInt8 is ModelInspectionResult.Unsupported)
    }

    @Test
    fun detectsOfficialCohereInt8WithoutDirHint() {
        val result = LocalModelImporter.inspectFiles(
            fileNames = listOf("cohere-encoder.int8.onnx", "cohere-decoder.int8.onnx", "tokens.txt"),
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.OFFLINE_COHERE, result.engineKind)
        assertEquals(Quantization.INT8, result.quantization)
    }

    @Test
    fun detectsStreamingZipformer() {
        val result = LocalModelImporter.inspectFiles(
            fileNames = listOf(
                "encoder-epoch-99-avg-1.int8.onnx",
                "decoder-epoch-99-avg-1.int8.onnx",
                "joiner-epoch-99-avg-1.int8.onnx",
                "tokens.txt",
            ),
            dirNameHint = "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.ONLINE_TRANSDUCER, result.engineKind)
        assertEquals(Quantization.INT8, result.quantization)
    }

    @Test
    fun detectsParakeetAndReportsAmbiguousTransducerWhenNoHint() {
        val parakeet = LocalModelImporter.inspectFiles(
            fileNames = listOf("encoder.fp16.onnx", "decoder.fp16.onnx", "joiner.fp16.onnx", "tokens.txt"),
            dirNameHint = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3",
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.OFFLINE_PARAKEET, parakeet.engineKind)
        assertEquals(Quantization.FP16, parakeet.quantization)

        val ambiguous = LocalModelImporter.inspectFiles(
            fileNames = listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
        ) as ModelInspectionResult.Ambiguous
        assertEquals(listOf(EngineKind.ONLINE_TRANSDUCER, EngineKind.OFFLINE_PARAKEET), ambiguous.candidates)

        val resolved = LocalModelImporter.inspectFiles(
            fileNames = listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
            preferredEngine = EngineKind.ONLINE_TRANSDUCER,
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.ONLINE_TRANSDUCER, resolved.engineKind)
    }

    @Test
    fun detectsMoonshineSenseVoiceAndWhisper() {
        val moonshine = LocalModelImporter.inspectFiles(
            fileNames = listOf("preprocess.onnx", "encode.int8.onnx", "uncached_decode.int8.onnx", "cached_decode.int8.onnx", "tokens.txt"),
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.OFFLINE_MOONSHINE, moonshine.engineKind)
        assertEquals(Quantization.INT8, moonshine.quantization)

        val senseVoice = LocalModelImporter.inspectFiles(
            fileNames = listOf("model.fp32.onnx", "tokens.txt"),
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.OFFLINE_SENSE_VOICE, senseVoice.engineKind)
        assertEquals(Quantization.FP32, senseVoice.quantization)

        val whisper = LocalModelImporter.inspectFiles(
            fileNames = listOf("tiny.en-encoder.int8.onnx", "tiny.en-decoder.int8.onnx", "tiny.en-tokens.txt"),
        ) as ModelInspectionResult.Valid
        assertEquals(EngineKind.OFFLINE_WHISPER, whisper.engineKind)
        assertEquals(Quantization.INT8, whisper.quantization)
    }

    @Test
    fun rejectsGgufPthAndMissingTokens() {
        val gguf = LocalModelImporter.inspectFiles(listOf("cohere-nano-Q4_K_M.gguf")) as ModelInspectionResult.Unsupported
        assertTrue(gguf.reason.contains(".gguf"))

        val pth = LocalModelImporter.inspectFiles(listOf("model.pth")) as ModelInspectionResult.Unsupported
        assertTrue(pth.reason.contains(".pth"))

        val noTokens = LocalModelImporter.inspectFiles(listOf("encoder.onnx", "decoder.onnx")) as ModelInspectionResult.Unsupported
        assertTrue(noTokens.reason.contains("tokens.txt"))
    }
}

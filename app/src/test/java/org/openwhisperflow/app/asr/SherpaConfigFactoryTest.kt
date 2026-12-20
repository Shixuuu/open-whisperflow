package org.openwhisperflow.app.asr

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

class SherpaConfigFactoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test(expected = ModelValidationException::class)
    fun rejectsCohereTranscribeInt4ExternalDataSpec() {
        val dir = tempFolder.newFolder("cohere-int4")
        val files = listOf(
            createFile(dir, "encoder.onnx", FileRole.ENCODER),
            createFile(dir, "encoder.onnx.data", FileRole.EXTERNAL_DATA),
            createFile(dir, "decoder.onnx", FileRole.DECODER),
            createFile(dir, "decoder.onnx.data", FileRole.EXTERNAL_DATA),
            createFile(dir, "tokens.txt", FileRole.TOKENS),
        )
        val spec = modelSpec(
            id = "cohere-nano-int4",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT4,
            languages = listOf("en", "fr"),
            files = files,
        )

        SherpaConfigFactory.build(spec, dir, numThreads = 2)
    }

    @Test(expected = ModelValidationException::class)
    fun rejectsOnnxGraphWithSymmetricMatMulNBitsWithoutZeroPoints() {
        val dir = tempFolder.newFolder("matmul-nbits")
        val enc = File(dir, "encoder.onnx").apply {
            writeText("onnx-proto MatMulNBits block_size 32")
        }
        val dec = File(dir, "decoder.onnx").apply { writeText("stub-decoder") }
        val tok = File(dir, "tokens.txt").apply { writeText("a 0\n") }
        val files = listOf(
            ModelFileSpec("encoder.onnx", enc.length(), role = FileRole.ENCODER),
            ModelFileSpec("decoder.onnx", dec.length(), role = FileRole.DECODER),
            ModelFileSpec("tokens.txt", tok.length(), role = FileRole.TOKENS),
        )
        val spec = modelSpec(
            id = "imported-cohere-bad",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT8,
            files = files,
        )

        SherpaConfigFactory.build(spec, dir)
    }

    @Test
    fun mapsCohereTranscribeInt8OfficialFilenames() {
        val dir = tempFolder.newFolder("cohere-int8")
        val files = listOf(
            createFile(dir, "cohere-encoder.int8.onnx", FileRole.ENCODER),
            createFile(dir, "cohere-decoder.int8.onnx", FileRole.DECODER),
            createFile(dir, "tokens.txt", FileRole.TOKENS),
        )
        val spec = modelSpec(
            id = "cohere-nano-int8",
            engineKind = EngineKind.OFFLINE_COHERE,
            quantization = Quantization.INT8,
            files = files,
        )

        val resolved = SherpaConfigFactory.build(spec, dir) as ResolvedSherpaConfig.Offline
        assertEquals(File(dir, "cohere-encoder.int8.onnx").absolutePath, resolved.config.modelConfig.cohereTranscribe.encoder)
        assertEquals(File(dir, "cohere-decoder.int8.onnx").absolutePath, resolved.config.modelConfig.cohereTranscribe.decoder)
    }

    @Test
    fun cohereFallsBackToEnglishForUnsupportedLanguageAndSanitizesUncompiledProvider() {
        val dir = tempFolder.newFolder("cohere-lang")
        val files = listOf(
            createFile(dir, "encoder.onnx", FileRole.ENCODER),
            createFile(dir, "decoder.onnx", FileRole.DECODER),
            createFile(dir, "tokens.txt", FileRole.TOKENS),
        )
        val spec = modelSpec(
            id = "cohere-lang",
            engineKind = EngineKind.OFFLINE_COHERE,
            languages = listOf("xx"),
            files = files,
        )

        val resolved = SherpaConfigFactory.build(spec, dir, provider = "qnn") as ResolvedSherpaConfig.Offline
        assertEquals("en", resolved.config.modelConfig.cohereTranscribe.language)
        assertEquals("cpu", resolved.config.modelConfig.provider)
    }

    @Test
    fun mapsOnlineZipformerTransducer() {
        val dir = tempFolder.newFolder("zipformer")
        val files = listOf(
            createFile(dir, "encoder.int8.onnx", FileRole.ENCODER),
            createFile(dir, "decoder.int8.onnx", FileRole.DECODER),
            createFile(dir, "joiner.int8.onnx", FileRole.JOINER),
            createFile(dir, "tokens.txt", FileRole.TOKENS),
        )
        val spec = modelSpec(
            id = "zipformer-en",
            engineKind = EngineKind.ONLINE_TRANSDUCER,
            streaming = true,
            files = files,
        )

        val resolved = SherpaConfigFactory.build(spec, dir) as ResolvedSherpaConfig.Online
        assertEquals(File(dir, "encoder.int8.onnx").absolutePath, resolved.config.modelConfig.transducer.encoder)
        assertEquals(File(dir, "decoder.int8.onnx").absolutePath, resolved.config.modelConfig.transducer.decoder)
        assertEquals(File(dir, "joiner.int8.onnx").absolutePath, resolved.config.modelConfig.transducer.joiner)
        assertEquals(File(dir, "tokens.txt").absolutePath, resolved.config.modelConfig.tokens)
    }

    @Test
    fun mapsMoonshineSenseVoiceParakeetAndWhisper() {
        val moonshineDir = tempFolder.newFolder("moonshine")
        val moonshineFiles = listOf(
            createFile(moonshineDir, "preprocess.onnx", FileRole.PREPROCESS),
            createFile(moonshineDir, "encode.int8.onnx", FileRole.ENCODER),
            createFile(moonshineDir, "uncached_decode.int8.onnx", FileRole.UNCACHED_DECODE),
            createFile(moonshineDir, "cached_decode.int8.onnx", FileRole.CACHED_DECODE),
            createFile(moonshineDir, "tokens.txt", FileRole.TOKENS),
        )
        val moonshine = SherpaConfigFactory.build(
            modelSpec("moonshine", EngineKind.OFFLINE_MOONSHINE, files = moonshineFiles),
            moonshineDir,
        ) as ResolvedSherpaConfig.Offline
        assertEquals(File(moonshineDir, "preprocess.onnx").absolutePath, moonshine.config.modelConfig.moonshine.preprocessor)
        assertEquals(File(moonshineDir, "cached_decode.int8.onnx").absolutePath, moonshine.config.modelConfig.moonshine.cachedDecoder)

        val senseDir = tempFolder.newFolder("sensevoice")
        val senseFiles = listOf(
            createFile(senseDir, "model.int8.onnx", FileRole.MODEL),
            createFile(senseDir, "tokens.txt", FileRole.TOKENS),
        )
        val sense = SherpaConfigFactory.build(
            modelSpec(
                "sense",
                EngineKind.OFFLINE_SENSE_VOICE,
                languages = listOf("zh", "en", "ja"),
                files = senseFiles,
            ),
            senseDir,
        ) as ResolvedSherpaConfig.Offline
        assertEquals(File(senseDir, "model.int8.onnx").absolutePath, sense.config.modelConfig.senseVoice.model)
        assertEquals("auto", sense.config.modelConfig.senseVoice.language)
        assertTrue(sense.config.modelConfig.senseVoice.useInverseTextNormalization)

        val parakeetDir = tempFolder.newFolder("parakeet")
        val parakeetFiles = listOf(
            createFile(parakeetDir, "encoder.int8.onnx", FileRole.ENCODER),
            createFile(parakeetDir, "decoder.int8.onnx", FileRole.DECODER),
            createFile(parakeetDir, "joiner.int8.onnx", FileRole.JOINER),
            createFile(parakeetDir, "tokens.txt", FileRole.TOKENS),
        )
        val parakeet = SherpaConfigFactory.build(
            modelSpec("parakeet", EngineKind.OFFLINE_PARAKEET, files = parakeetFiles),
            parakeetDir,
        ) as ResolvedSherpaConfig.Offline
        assertEquals(File(parakeetDir, "joiner.int8.onnx").absolutePath, parakeet.config.modelConfig.transducer.joiner)

        val whisperDir = tempFolder.newFolder("whisper")
        val whisperFiles = listOf(
            createFile(whisperDir, "tiny.en-encoder.int8.onnx", FileRole.ENCODER),
            createFile(whisperDir, "tiny.en-decoder.int8.onnx", FileRole.DECODER),
            createFile(whisperDir, "tokens.txt", FileRole.TOKENS),
        )
        val whisper = SherpaConfigFactory.build(
            modelSpec("whisper", EngineKind.OFFLINE_WHISPER, files = whisperFiles),
            whisperDir,
        ) as ResolvedSherpaConfig.Offline
        assertEquals(File(whisperDir, "tiny.en-encoder.int8.onnx").absolutePath, whisper.config.modelConfig.whisper.encoder)
        assertEquals("transcribe", whisper.config.modelConfig.whisper.task)
    }

    @Test(expected = ModelValidationException::class)
    fun rejectsMissingRequiredModelFile() {
        val dir = tempFolder.newFolder("missing")
        val files = listOf(
            createFile(dir, "encoder.onnx", FileRole.ENCODER),
            ModelFileSpec("decoder.onnx", 10L, role = FileRole.DECODER),
            createFile(dir, "tokens.txt", FileRole.TOKENS),
        )
        SherpaConfigFactory.build(
            modelSpec("cohere-missing", EngineKind.OFFLINE_COHERE, files = files),
            dir,
        )
    }

    @Test(expected = ModelValidationException::class)
    fun rejectsGgufModelFiles() {
        val dir = tempFolder.newFolder("gguf")
        createFile(dir, "model.gguf", FileRole.MODEL)
        SherpaConfigFactory.build(
            modelSpec("bad-gguf", EngineKind.OFFLINE_WHISPER, files = emptyList()),
            dir,
        )
    }

    private fun createFile(dir: File, name: String, role: FileRole): ModelFileSpec {
        val file = File(dir, name)
        file.writeText("stub-$name")
        return ModelFileSpec(relativePath = name, sizeBytes = file.length(), role = role)
    }

    private fun modelSpec(
        id: String,
        engineKind: EngineKind,
        quantization: Quantization = Quantization.INT8,
        languages: List<String> = listOf("en"),
        streaming: Boolean = false,
        files: List<ModelFileSpec>,
    ): ModelSpec = ModelSpec(
        id = ModelId(id),
        displayName = id,
        repoId = "test/$id",
        engineKind = engineKind,
        quantization = quantization,
        languages = languages,
        totalSizeBytes = files.sumOf { it.sizeBytes },
        license = "Apache-2.0",
        origin = ModelOrigin.CURATED_REMOTE,
        streaming = streaming,
        files = files,
        tagline = "test",
    )
}

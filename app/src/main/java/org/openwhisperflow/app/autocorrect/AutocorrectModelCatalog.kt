package org.openwhisperflow.app.autocorrect

import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

enum class AutocorrectArchitecture {
    SEQ2SEQ_T5,
    CAUSAL_LM,
}

data class AutocorrectModelSpec(
    val modelSpec: ModelSpec,
    val architecture: AutocorrectArchitecture = AutocorrectArchitecture.SEQ2SEQ_T5,
    val promptPrefix: String,
    val promptSuffix: String = "",
    val encoderRelativePath: String,
    val decoderRelativePath: String,
    val tokenizerRelativePath: String,
    val externalDataRelativePath: String? = null,
    val decoderStartTokenId: Long = 0L,
    val eosTokenId: Long = 1L,
    val stopTokenIds: LongArray = longArrayOf(eosTokenId),
    val padTokenId: Long = 0L,
    val maxInputTokens: Int = 128,
    val maxNewTokens: Int = 128,
    val recommendedThreads: Int = 2,
) {
    val id: ModelId get() = modelSpec.id
    val repoId: String get() = modelSpec.repoId
    val displayName: String get() = modelSpec.displayName
    val totalSizeBytes: Long get() = modelSpec.totalSizeBytes

    fun formatPrompt(rawClause: String): String = "$promptPrefix$rawClause$promptSuffix"
}

object AutocorrectModelCatalog {
    const val LFM25_350M_ID = "autocorrect-lfm25-350m-q4f16"
    const val COEDIT_SMALL_ID = "autocorrect-coedit-small"
    const val T5_TINY_GEC_ID = "autocorrect-t5-tiny-gec"
    const val COEDIT_PROMPT_PREFIX = "Fix grammatical errors in this sentence: "

    // Empirically tuned 1-shot LFM2.5 chat prompt (P8_1shot_short):
    // - Uses exact LFM2.5 <|startoftext|>/<|im_start|>/<|im_end|> chat template.
    // - "Fix: " prefix prevents the instruct model from answering questions as a chatbot.
    // - Measured on vivo X200 FE (MT6989, 4 threads, q4f16): ~230-260 ms prefill + ~29 ms/tok (~35 tok/s).
    const val LFM25_PROMPT_PREFIX =
        "<|startoftext|><|im_start|>system\n" +
            "Fix grammar, spelling, homophones, capitalization, and punctuation only. Never answer questions or add words.<|im_end|>\n" +
            "<|im_start|>user\n" +
            "Fix: can you help me find there house<|im_end|>\n" +
            "<|im_start|>assistant\n" +
            "Can you help me find their house?<|im_end|>\n" +
            "<|im_start|>user\n" +
            "Fix: "
    const val LFM25_PROMPT_SUFFIX = "<|im_end|>\n<|im_start|>assistant\n"

    val LFM25_350M_Q4F16 = AutocorrectModelSpec(
        modelSpec = ModelSpec(
            id = ModelId(LFM25_350M_ID),
            displayName = "LFM2.5 350M (Q4F16)",
            repoId = "onnx-community/LFM2.5-350M-ONNX",
            engineKind = EngineKind.OFFLINE_WHISPER,
            quantization = Quantization.INT4,
            languages = listOf("en", "ja", "ko", "fr", "es", "de", "it", "pt", "ar", "zh"),
            totalSizeBytes = 258_451_784L,
            license = "LFM-1.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec(
                    relativePath = "onnx/model_q4f16.onnx",
                    sizeBytes = 182_827L,
                    sha256 = "3012c28a119828561c90196331435d91c43c1a6ab4898ac79715585fff1dff85",
                    role = FileRole.DECODER,
                ),
                ModelFileSpec(
                    relativePath = "onnx/model_q4f16.onnx_data",
                    sizeBytes = 254_965_760L,
                    sha256 = "9256ecd417b801b441d926ebe5ead4ebf50ac1a5a0f8f7914cf60d9d6452ef69",
                    role = FileRole.EXTERNAL_DATA,
                ),
                ModelFileSpec(
                    relativePath = "tokenizer.json",
                    sizeBytes = 3_297_793L,
                    sha256 = "29d43b4be8e8a896fefd7cd836ca6d6b4eedd249f823866ce0453b368e646f49",
                    role = FileRole.TOKENS,
                ),
                ModelFileSpec(
                    relativePath = "config.json",
                    sizeBytes = 1_443L,
                    sha256 = "544d8d604bacf4cb89383c49c9a54621afa26a6741f3f55fd8b840ca1d640419",
                    role = FileRole.OTHER,
                ),
                ModelFileSpec(
                    relativePath = "generation_config.json",
                    sizeBytes = 136L,
                    sha256 = "94bfac0e1c207691baf4e172389a8efb114f8b60eb3a5c07a2f418aefa8f8bb6",
                    role = FileRole.OTHER,
                ),
                ModelFileSpec(
                    relativePath = "tokenizer_config.json",
                    sizeBytes = 3_825L,
                    sha256 = "e70cd070c2696bf1b0f1ad303c34502753670cca6f844637821cb1c37e6bea8d",
                    role = FileRole.OTHER,
                ),
            ),
            tagline = "LiquidAI LFM2.5-350M contextual grammar, homophone & punctuation autocorrect (246 MiB, 93/93 MatMulNBits w/ zero_points)",
            recommended = true,
        ),
        architecture = AutocorrectArchitecture.CAUSAL_LM,
        promptPrefix = LFM25_PROMPT_PREFIX,
        promptSuffix = LFM25_PROMPT_SUFFIX,
        encoderRelativePath = "onnx/model_q4f16.onnx",
        decoderRelativePath = "onnx/model_q4f16.onnx",
        tokenizerRelativePath = "tokenizer.json",
        externalDataRelativePath = "onnx/model_q4f16.onnx_data",
        decoderStartTokenId = 1L,
        eosTokenId = 7L,
        stopTokenIds = longArrayOf(7L, 2L),
        padTokenId = 0L,
        maxInputTokens = 256,
        maxNewTokens = 128,
        recommendedThreads = 4,
    )

    val COEDIT_SMALL = AutocorrectModelSpec(
        modelSpec = ModelSpec(
            id = ModelId(COEDIT_SMALL_ID),
            displayName = "CoEdIT Small Grammar (INT8)",
            repoId = "vikasghodke/quietchip-grammar-coedit-small-onnx",
            engineKind = EngineKind.OFFLINE_WHISPER,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = 97_078_124L,
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec(
                    relativePath = "onnx/encoder_model_quantized.onnx",
                    sizeBytes = 35_612_462L,
                    sha256 = "e0702900abf4fa905feae13ba67e6a0b5229170add10b78067482ecbad97d203",
                    role = FileRole.ENCODER,
                ),
                ModelFileSpec(
                    relativePath = "onnx/decoder_model_merged_quantized.onnx",
                    sizeBytes = 59_041_810L,
                    sha256 = "bd7fb9b85b603faf4056399433a901a8afde0fe118319b85b7b82e5e7a6822a9",
                    role = FileRole.DECODER,
                ),
                ModelFileSpec(
                    relativePath = "tokenizer.json",
                    sizeBytes = 2_422_234L,
                    sha256 = "4d4b21a8cc7c0407dafd8ac6215269cd05c8e49a521c3580479b567879526160",
                    role = FileRole.TOKENS,
                ),
                ModelFileSpec(
                    relativePath = "config.json",
                    sizeBytes = 1_506L,
                    sha256 = "f8045e716db6684883b20b6274c39cf59e6e84c148542d33c6d01de7574b6b18",
                    role = FileRole.OTHER,
                ),
                ModelFileSpec(
                    relativePath = "generation_config.json",
                    sizeBytes = 112L,
                    sha256 = "e6bacb7faf7c3268de56b772c5b53f926545e0507686216bee531d2abc997fba",
                    role = FileRole.OTHER,
                ),
            ),
            tagline = "Minimal-edit contextual grammar, agreement, tense, and punctuation (92.6 MiB)",
            recommended = false,
        ),
        architecture = AutocorrectArchitecture.SEQ2SEQ_T5,
        promptPrefix = COEDIT_PROMPT_PREFIX,
        encoderRelativePath = "onnx/encoder_model_quantized.onnx",
        decoderRelativePath = "onnx/decoder_model_merged_quantized.onnx",
        tokenizerRelativePath = "tokenizer.json",
    )

    val T5_TINY_GEC = AutocorrectModelSpec(
        modelSpec = ModelSpec(
            id = ModelId(T5_TINY_GEC_ID),
            displayName = "T5 Tiny GEC Hone (INT8)",
            repoId = "rabden/t5-tiny-gec-hone",
            engineKind = EngineKind.OFFLINE_WHISPER,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = 34_838_884L,
            license = "MIT",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec(
                    relativePath = "onnx/encoder_model_quantized.onnx",
                    sizeBytes = 11_507_979L,
                    sha256 = "baa41f33481ca2db5d2b458d3bd50a879f0b6b054fd101fa1e68bb3c41b724a4",
                    role = FileRole.ENCODER,
                ),
                ModelFileSpec(
                    relativePath = "onnx/decoder_model_merged_quantized.onnx",
                    sizeBytes = 20_906_227L,
                    sha256 = "dfce028e696fcb8156ac3571acf8eafca650768453bdcd6295fda910ae61d6d9",
                    role = FileRole.DECODER,
                ),
                ModelFileSpec(
                    relativePath = "tokenizer.json",
                    sizeBytes = 2_422_164L,
                    sha256 = "d7af4599a1914d04aaf44839418757f40ccca4c78033edeba369484978378335",
                    role = FileRole.TOKENS,
                ),
                ModelFileSpec(
                    relativePath = "config.json",
                    sizeBytes = 1_089L,
                    sha256 = "d06a1074bdcca5fbf9f82cc8b5255d26a188eeaf432e4a061f34a693f376c1cf",
                    role = FileRole.OTHER,
                ),
                ModelFileSpec(
                    relativePath = "generation_config.json",
                    sizeBytes = 225L,
                    sha256 = "1b2228d5cc5a1c71b8a6301b2789c852a0db9f32a4a07bd83e69a61b14027b57",
                    role = FileRole.OTHER,
                ),
            ),
            tagline = "Ultra-light fallback for low-RAM devices (33.2 MiB)",
            recommended = false,
        ),
        architecture = AutocorrectArchitecture.SEQ2SEQ_T5,
        promptPrefix = "",
        encoderRelativePath = "onnx/encoder_model_quantized.onnx",
        decoderRelativePath = "onnx/decoder_model_merged_quantized.onnx",
        tokenizerRelativePath = "tokenizer.json",
    )

    val DEFAULT: AutocorrectModelSpec = LFM25_350M_Q4F16
    val ALL: List<AutocorrectModelSpec> = listOf(LFM25_350M_Q4F16, COEDIT_SMALL, T5_TINY_GEC)

    fun byId(id: ModelId): AutocorrectModelSpec? = ALL.firstOrNull { it.id == id }
}

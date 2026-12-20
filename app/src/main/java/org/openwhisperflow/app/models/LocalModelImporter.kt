package org.openwhisperflow.app.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

sealed interface ModelInspectionResult {
    data class Valid(
        val engineKind: EngineKind,
        val quantization: Quantization,
        val files: List<String>,
        val suggestedName: String,
    ) : ModelInspectionResult

    data class Ambiguous(
        val candidates: List<EngineKind>,
        val quantization: Quantization,
        val files: List<String>,
        val suggestedName: String,
    ) : ModelInspectionResult

    data class Unsupported(val reason: String) : ModelInspectionResult
}

sealed interface ImportResult {
    data class Success(
        val spec: ModelSpec,
        val localDirPath: String,
    ) : ImportResult

    data class NeedsEngineChoice(
        val candidates: List<EngineKind>,
        val quantization: Quantization,
        val fileNames: List<String>,
        val displayName: String,
    ) : ImportResult

    data class Error(val message: String) : ImportResult
}

private data class ResolvedSafFile(
    val name: String,
    val sizeBytes: Long,
    val openStream: () -> java.io.InputStream?,
)

class LocalModelImporter(
    private val context: Context,
    private val modelsRootDir: File = File(context.filesDir, "models"),
) {
    suspend fun importFromUris(
        uris: List<Uri>,
        displayName: String? = null,
        preferredEngine: EngineKind? = null,
    ): ImportResult = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext ImportResult.Error("No files selected.")
        }
        val resolver = context.contentResolver
        val entries = uris.mapNotNull { uri ->
            val (name, size) = queryUriMetadata(uri)
            name?.let {
                ResolvedSafFile(
                    name = File(it).name,
                    sizeBytes = size,
                    openStream = { resolver.openInputStream(uri) },
                )
            }
        }
        importResolvedFiles(entries, displayName, preferredEngine)
    }

    suspend fun importFromTreeUri(
        treeUri: Uri,
        preferredEngine: EngineKind? = null,
    ): ImportResult = withContext(Dispatchers.IO) {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: return@withContext ImportResult.Error("Could not open selected folder.")
        val resolver = context.contentResolver
        val entries = tree.listFiles()
            .filter { it.isFile && !it.name.isNullOrBlank() }
            .map { doc ->
                val name = File(doc.name!!).name
                ResolvedSafFile(
                    name = name,
                    sizeBytes = doc.length().coerceAtLeast(0L),
                    openStream = { resolver.openInputStream(doc.uri) },
                )
            }
        importResolvedFiles(entries, tree.name, preferredEngine)
    }

    private fun importResolvedFiles(
        entries: List<ResolvedSafFile>,
        displayNameHint: String?,
        preferredEngine: EngineKind?,
    ): ImportResult {
        if (entries.isEmpty()) {
            return ImportResult.Error("Selected location contains no readable files.")
        }
        val inspection = inspectFiles(
            fileNames = entries.map { it.name },
            dirNameHint = displayNameHint,
            preferredEngine = preferredEngine,
        )
        return when (inspection) {
            is ModelInspectionResult.Unsupported -> ImportResult.Error(inspection.reason)
            is ModelInspectionResult.Ambiguous -> ImportResult.NeedsEngineChoice(
                candidates = inspection.candidates,
                quantization = inspection.quantization,
                fileNames = inspection.files,
                displayName = displayNameHint?.takeIf { it.isNotBlank() } ?: inspection.suggestedName,
            )
            is ModelInspectionResult.Valid -> copyValidatedFiles(entries, inspection, displayNameHint)
        }
    }

    private fun copyValidatedFiles(
        entries: List<ResolvedSafFile>,
        inspection: ModelInspectionResult.Valid,
        displayNameHint: String?,
    ): ImportResult {
        val wantedNames = inspection.files.toSet()
        val selected = entries.filter { it.name in wantedNames }
        val rawName = displayNameHint?.takeIf { it.isNotBlank() } ?: inspection.suggestedName
        val slug = rawName.lowercase(Locale.US).replace(Regex("[^a-z0-9._-]+"), "-").trim('-').ifEmpty { "imported" }
        val idValue = "local-$slug-${System.currentTimeMillis() % 100_000}"
        val targetDir = File(File(modelsRootDir, "imported"), idValue)
        targetDir.mkdirs()

        return try {
            val fileSpecs = mutableListOf<ModelFileSpec>()
            for (entry in selected) {
                val safeName = File(entry.name).name
                val partFile = File(targetDir, "$safeName.part")
                val finalFile = File(targetDir, safeName)
                val input = entry.openStream()
                    ?: throw IllegalStateException("Could not open $safeName for reading.")
                var copiedBytes = 0L
                input.use { src ->
                    FileOutputStream(partFile).use { dst ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = src.read(buffer)
                            if (read <= 0) break
                            dst.write(buffer, 0, read)
                            copiedBytes += read
                        }
                        dst.flush()
                    }
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                fileSpecs += ModelFileSpec(
                    relativePath = safeName,
                    sizeBytes = copiedBytes,
                    sha256 = null,
                    role = classifyFileRole(safeName),
                )
            }
            File(targetDir, ModelDownloader.READY_MARKER_FILE).writeText("ready\n", Charsets.UTF_8)
            val copiedFiles = targetDir.listFiles()?.toList().orEmpty()
            val graphError = OnnxRuntimeCompatibility.findUnsafeOnnxFile(copiedFiles)
            if (graphError != null) {
                targetDir.deleteRecursively()
                return ImportResult.Error(graphError)
            }
            val spec = ModelSpec(
                id = ModelId(idValue),
                displayName = rawName,
                repoId = "local/$idValue",
                engineKind = inspection.engineKind,
                quantization = inspection.quantization,
                languages = listOf("multi"),
                totalSizeBytes = fileSpecs.sumOf { it.sizeBytes },
                license = "local",
                origin = ModelOrigin.LOCAL_IMPORT,
                streaming = inspection.engineKind == EngineKind.ONLINE_TRANSDUCER,
                files = fileSpecs,
                tagline = "Imported local ${inspection.quantization.name.lowercase(Locale.US)} ONNX model",
                recommended = false,
            )
            ImportResult.Success(spec = spec, localDirPath = targetDir.absolutePath)
        } catch (e: Exception) {
            targetDir.deleteRecursively()
            ImportResult.Error("Import failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun queryUriMetadata(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                }
            }
        if (name == null) {
            name = uri.lastPathSegment?.substringAfterLast('/')
        }
        return name to size
    }

    companion object {
        private val UNSUPPORTED_EXTENSIONS = setOf(".gguf", ".pth", ".pt", ".safetensors", ".ckpt", ".bin")
        private val INT4_REGEX = Regex("""(^|[._-])(int4|q4)([._-]|$)""")
        private val INT8_REGEX = Regex("""(^|[._-])(int8|q8)([._-]|$)""")
        private val FP16_REGEX = Regex("""(^|[._-])(fp16|f16)([._-]|$)""")
        private val FP32_REGEX = Regex("""(^|[._-])(fp32|f32)([._-]|$)""")

        fun inspectFiles(
            fileNames: List<String>,
            dirNameHint: String? = null,
            preferredEngine: EngineKind? = null,
        ): ModelInspectionResult {
            val cleaned = fileNames.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) {
                return ModelInspectionResult.Unsupported("No model files provided.")
            }

            val lowerNames = cleaned.map { it.lowercase(Locale.US) }
            val hasOnnx = lowerNames.any { it.endsWith(".onnx") }
            val badFile = lowerNames.firstOrNull { name -> UNSUPPORTED_EXTENSIONS.any { name.endsWith(it) } }
            if (!hasOnnx && badFile != null) {
                val ext = badFile.substringAfterLast('.')
                return ModelInspectionResult.Unsupported(
                    "Unsupported .$ext model format. Open WhisperFlow runs sherpa-onnx ONNX models (encoder/decoder/model .onnx + tokens.txt).",
                )
            }
            if (!hasOnnx) {
                return ModelInspectionResult.Unsupported(
                    "No .onnx model files found. Select a sherpa-onnx model folder containing .onnx files and tokens.txt.",
                )
            }

            val usableFiles = cleaned.filter { name ->
                val lower = name.lowercase(Locale.US)
                lower.endsWith(".onnx") || lower.endsWith(".onnx.data") || lower.endsWith("tokens.txt")
            }
            val usableLower = usableFiles.map { it.lowercase(Locale.US) }
            val baseNamesLower = usableLower.map { it.substringAfterLast('/') }

            val hasTokens = baseNamesLower.any { it.endsWith("tokens.txt") }
            if (!hasTokens) {
                return ModelInspectionResult.Unsupported(
                    "Missing tokens.txt. Include tokens.txt (or <prefix>-tokens.txt) alongside the .onnx files.",
                )
            }

            val hint = listOfNotNull(dirNameHint, *cleaned.toTypedArray()).joinToString(" ").lowercase(Locale.US)
            val quant = detectQuantization(usableFiles + listOfNotNull(dirNameHint))
            val compatError = OnnxRuntimeCompatibility.incompatibilityReason(usableFiles, quant, dirNameHint)
            if (compatError != null) {
                return ModelInspectionResult.Unsupported(compatError)
            }
            val hasPreprocess = baseNamesLower.any { it.contains("preprocess") && it.endsWith(".onnx") }
            val hasUncached = baseNamesLower.any { it.contains("uncached_decode") && it.endsWith(".onnx") }
            val hasCached = baseNamesLower.any { it.contains("cached_decode") && it.endsWith(".onnx") }
            val hasEncodeOnly = baseNamesLower.any { it.contains("encode") && !it.contains("encoder") && it.endsWith(".onnx") }
            val hasEncoder = baseNamesLower.any { it.contains("encoder") && it.endsWith(".onnx") }
            val hasDecoder = baseNamesLower.any { it.contains("decoder") && it.endsWith(".onnx") }
            val hasJoiner = baseNamesLower.any { it.contains("joiner") && it.endsWith(".onnx") }
            val hasCohereNamed = baseNamesLower.any {
                (it.contains("cohere-encoder") || it.contains("cohere-decoder")) && it.endsWith(".onnx")
            }
            val hasSingleModel = baseNamesLower.any { it.startsWith("model") && it.endsWith(".onnx") }

            val suggestedName = dirNameHint?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: usableFiles.first().substringBeforeLast('.').ifBlank { "Imported ONNX Model" }

            if (hasPreprocess && hasEncodeOnly && hasUncached && hasCached) {
                return ModelInspectionResult.Valid(EngineKind.OFFLINE_MOONSHINE, quant, usableFiles, suggestedName)
            }

            if (hasCohereNamed || (hasEncoder && hasDecoder && !hasJoiner && hint.contains("cohere"))) {
                return ModelInspectionResult.Valid(EngineKind.OFFLINE_COHERE, quant, usableFiles, suggestedName)
            }

            if (hasEncoder && hasDecoder && hasJoiner) {
                val resolved = when {
                    preferredEngine == EngineKind.ONLINE_TRANSDUCER ||
                        preferredEngine == EngineKind.OFFLINE_PARAKEET -> preferredEngine
                    hint.contains("streaming") || hint.contains("zipformer") || hint.contains("online") ->
                        EngineKind.ONLINE_TRANSDUCER
                    hint.contains("parakeet") || hint.contains("nemo") || hint.contains("tdt") ->
                        EngineKind.OFFLINE_PARAKEET
                    else -> null
                }
                return if (resolved != null) {
                    ModelInspectionResult.Valid(resolved, quant, usableFiles, suggestedName)
                } else {
                    ModelInspectionResult.Ambiguous(
                        candidates = listOf(EngineKind.ONLINE_TRANSDUCER, EngineKind.OFFLINE_PARAKEET),
                        quantization = quant,
                        files = usableFiles,
                        suggestedName = suggestedName,
                    )
                }
            }

            if (hasSingleModel && (hint.contains("sense") || (!hasEncoder && !hasDecoder))) {
                return ModelInspectionResult.Valid(EngineKind.OFFLINE_SENSE_VOICE, quant, usableFiles, suggestedName)
            }

            if (hasEncoder && hasDecoder) {
                return ModelInspectionResult.Valid(EngineKind.OFFLINE_WHISPER, quant, usableFiles, suggestedName)
            }

            return ModelInspectionResult.Unsupported(
                "Unrecognized ONNX model layout. Expected Cohere/Whisper (encoder + decoder), Zipformer/Parakeet (encoder + decoder + joiner), Moonshine, or SenseVoice files with tokens.txt.",
            )
        }

        fun detectQuantization(names: List<String>): Quantization {
            val combined = names.joinToString(" ").lowercase(Locale.US)
            return when {
                INT4_REGEX.containsMatchIn(combined) -> Quantization.INT4
                INT8_REGEX.containsMatchIn(combined) -> Quantization.INT8
                FP16_REGEX.containsMatchIn(combined) -> Quantization.FP16
                FP32_REGEX.containsMatchIn(combined) -> Quantization.FP32
                else -> Quantization.UNKNOWN
            }
        }

        fun classifyFileRole(fileName: String): FileRole {
            val lower = fileName.substringAfterLast('/').lowercase(Locale.US)
            return when {
                lower.endsWith("tokens.txt") -> FileRole.TOKENS
                lower.endsWith(".onnx.data") -> FileRole.EXTERNAL_DATA
                lower.contains("preprocess") -> FileRole.PREPROCESS
                lower.contains("uncached_decode") -> FileRole.UNCACHED_DECODE
                lower.contains("cached_decode") -> FileRole.CACHED_DECODE
                lower.contains("joiner") -> FileRole.JOINER
                lower.contains("encoder") || lower.startsWith("encode.") -> FileRole.ENCODER
                lower.contains("decoder") -> FileRole.DECODER
                lower.startsWith("model") && lower.endsWith(".onnx") -> FileRole.MODEL
                else -> FileRole.OTHER
            }
        }
    }
}

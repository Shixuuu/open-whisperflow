package org.openwhisperflow.app.models

import java.io.File
import java.util.Locale
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

/**
 * Guards against ONNX graphs known to crash ONNX Runtime 1.28.2 (ArmKleidiAI BF16
 * MatMulNBits PrePack NULL dereference on ARM64 BF16 CPUs such as Dimensity 9300+ / MT6989).
 */
object OnnxRuntimeCompatibility {
    val UNSUPPORTED_MODEL_IDS: Set<String> = setOf(
        "cohere-nano-int4",
    )

    val UNSUPPORTED_REPO_IDS: Set<String> = setOf(
        "sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4",
        "sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
    )

    private const val MAX_GRAPH_SCAN_BYTES = 4L * 1024L * 1024L
    private val MATMUL_NBITS_BYTES = "MatMulNBits".toByteArray(Charsets.US_ASCII)
    private val ZERO_POINTS_BYTES = "zero_points".toByteArray(Charsets.US_ASCII)

    fun incompatibilityReason(spec: ModelSpec): String? {
        val idLower = spec.id.value.lowercase(Locale.US)
        val repoLower = spec.repoId.lowercase(Locale.US)
        if (idLower in UNSUPPORTED_MODEL_IDS || repoLower in UNSUPPORTED_REPO_IDS) {
            return "Model '${spec.displayName}' uses symmetric MatMulNBits weights that crash ONNX Runtime 1.28.2 on ARM64 BF16 CPUs. Use official Cohere Transcribe 2.0 Nano (int8) instead."
        }
        val hasExternalData = spec.files.any {
            it.role == FileRole.EXTERNAL_DATA || it.relativePath.lowercase(Locale.US).endsWith(".onnx.data")
        }
        if (spec.quantization == Quantization.INT4 && hasExternalData) {
            return "Model '${spec.displayName}' uses INT4 external-data ONNX weights unsupported by ONNX Runtime 1.28.2 on ARM64 BF16 CPUs. Use a self-contained int8 export instead."
        }
        return null
    }

    fun incompatibilityReason(
        fileNames: List<String>,
        quantization: Quantization,
        repoOrDirHint: String?,
    ): String? {
        val hintLower = repoOrDirHint?.lowercase(Locale.US).orEmpty()
        if (UNSUPPORTED_REPO_IDS.any { hintLower.contains(it) }) {
            return "This Cohere export uses symmetric MatMulNBits weights that crash ONNX Runtime 1.28.2 on ARM64 BF16 CPUs. Use csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8 instead."
        }
        val hasExternalData = fileNames.any { it.lowercase(Locale.US).endsWith(".onnx.data") }
        if (quantization == Quantization.INT4 && hasExternalData) {
            return "INT4 ONNX models with external .onnx.data weights crash ONNX Runtime 1.28.2 on ARM64 BF16 CPUs. Use a self-contained int8 export instead."
        }
        return null
    }

    fun findUnsafeOnnxFile(dirFiles: List<File>): String? {
        val hasAnyExternalData = dirFiles.any { it.name.lowercase(Locale.US).endsWith(".onnx.data") }
        for (file in dirFiles) {
            val lower = file.name.lowercase(Locale.US)
            if (!lower.endsWith(".onnx")) continue
            val hasSidecar = File(file.parentFile, "${file.name}.data").exists()
            if (!hasSidecar && !hasAnyExternalData && file.length() > MAX_GRAPH_SCAN_BYTES) continue
            if (file.length() > MAX_GRAPH_SCAN_BYTES) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            if (containsBytes(bytes, MATMUL_NBITS_BYTES) && !containsBytes(bytes, ZERO_POINTS_BYTES)) {
                return "Model graph '${file.name}' uses symmetric MatMulNBits ops without zero_points, which crash ONNX Runtime 1.28.2 on ARM64 BF16 CPUs. Use a self-contained int8 model instead."
            }
        }
        return null
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        val limit = haystack.size - needle.size
        var i = 0
        while (i <= limit) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) {
                j++
            }
            if (j == needle.size) return true
            i++
        }
        return false
    }
}

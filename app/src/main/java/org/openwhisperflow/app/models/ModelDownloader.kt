package org.openwhisperflow.app.models

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.openwhisperflow.app.core.ModelDownloadProgress
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.MonotonicClock

class ModelDownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

class ModelDownloader(
    private val httpClient: OkHttpClient = HuggingFaceApiClient.defaultHttpClient(),
    private val tokenStore: TokenStore = InMemoryTokenStore(),
    private val baseUrl: String = HuggingFaceApiClient.DEFAULT_BASE_URL,
    private val clock: MonotonicClock = MonotonicClock { System.currentTimeMillis() },
) {
    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val activeCalls = ConcurrentHashMap<ModelId, Call>()

    fun download(spec: ModelSpec, targetDir: File): Flow<ModelDownloadProgress> = flow {
        require(spec.files.isNotEmpty()) { "Model ${spec.id.value} has no files to download" }
        targetDir.mkdirs()

        val totalExpectedBytes = spec.files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            .takeIf { it > 0L } ?: spec.totalSizeBytes.coerceAtLeast(0L)

        var completedBytes = 0L
        val startedAtMs = clock.nowMs()
        val readyMarker = File(targetDir, READY_MARKER_FILE)
        if (readyMarker.exists()) {
            readyMarker.delete()
        }

        try {
            for (fileSpec in spec.files) {
                currentCoroutineContext().ensureActive()
                val safeRelative = sanitizeRelativePath(fileSpec.relativePath)
                val targetFile = File(targetDir, safeRelative)
                targetFile.parentFile?.mkdirs()

                if (isExistingFileValid(targetFile, fileSpec)) {
                    completedBytes += targetFile.length()
                    emit(progress(spec.id, completedBytes, totalExpectedBytes, startedAtMs, clock.nowMs()))
                    continue
                }

                val partFile = File(targetDir, "$safeRelative.part")
                partFile.parentFile?.mkdirs()
                val downloaded = downloadSingleFile(
                    spec = spec,
                    fileSpec = fileSpec,
                    partFile = partFile,
                    targetFile = targetFile,
                    baseCompletedBytes = completedBytes,
                    totalExpectedBytes = totalExpectedBytes,
                    startedAtMs = startedAtMs,
                    emitProgress = { emit(it) },
                )
                completedBytes += downloaded
            }

            readyMarker.writeText("ready\n", Charsets.UTF_8)
            emit(progress(spec.id, completedBytes, maxOf(totalExpectedBytes, completedBytes), startedAtMs, clock.nowMs()))
        } finally {
            activeCalls.remove(spec.id)
        }
    }.flowOn(Dispatchers.IO)

    fun cancel(modelId: ModelId) {
        activeCalls.remove(modelId)?.cancel()
    }

    private suspend fun downloadSingleFile(
        spec: ModelSpec,
        fileSpec: ModelFileSpec,
        partFile: File,
        targetFile: File,
        baseCompletedBytes: Long,
        totalExpectedBytes: Long,
        startedAtMs: Long,
        emitProgress: suspend (ModelDownloadProgress) -> Unit,
    ): Long {
        val existingLength = if (partFile.exists()) partFile.length() else 0L
        val resumeOffset = if (fileSpec.sizeBytes > 0L && existingLength > fileSpec.sizeBytes) {
            partFile.delete()
            0L
        } else {
            existingLength
        }

        val url = "$normalizedBaseUrl/${spec.repoId}/resolve/main/${fileSpec.relativePath}"
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", HuggingFaceApiClient.USER_AGENT)
        tokenStore.getToken()?.let { token ->
            requestBuilder.header("Authorization", "Bearer $token")
        }
        if (resumeOffset > 0L) {
            requestBuilder.header("Range", "bytes=$resumeOffset-")
        }

        val call = httpClient.newCall(requestBuilder.build())
        activeCalls[spec.id] = call

        call.execute().use { response ->
            if (response.code == 416 && partFile.exists()) {
                verifyAndPromote(partFile, targetFile, fileSpec)
                val finalSize = targetFile.length()
                emitProgress(progress(spec.id, baseCompletedBytes + finalSize, totalExpectedBytes, startedAtMs, clock.nowMs()))
                return finalSize
            }

            if (!response.isSuccessful && response.code != 206) {
                throw ModelDownloadException("Download failed for ${fileSpec.relativePath}: HTTP ${response.code}")
            }

            val append = response.code == 206 && resumeOffset > 0L
            var fileBytesWritten = if (append) resumeOffset else 0L
            val body = response.body ?: throw ModelDownloadException("Empty response body for ${fileSpec.relativePath}")
            var lastEmitMs = 0L

            emitProgress(progress(spec.id, baseCompletedBytes + fileBytesWritten, totalExpectedBytes, startedAtMs, clock.nowMs()))

            body.byteStream().use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        fileBytesWritten += read
                        val nowMs = clock.nowMs()
                        if (nowMs - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS) {
                            lastEmitMs = nowMs
                            emitProgress(progress(spec.id, baseCompletedBytes + fileBytesWritten, totalExpectedBytes, startedAtMs, nowMs))
                        }
                    }
                    output.flush()
                }
            }

            verifyAndPromote(partFile, targetFile, fileSpec)
            val finalSize = targetFile.length()
            emitProgress(progress(spec.id, baseCompletedBytes + finalSize, totalExpectedBytes, startedAtMs, clock.nowMs()))
            return finalSize
        }
    }

    private fun verifyAndPromote(partFile: File, targetFile: File, fileSpec: ModelFileSpec) {
        if (fileSpec.sizeBytes > 0L && partFile.length() != fileSpec.sizeBytes) {
            throw ModelDownloadException(
                "Size mismatch for ${fileSpec.relativePath}: expected ${fileSpec.sizeBytes} bytes, got ${partFile.length()}",
            )
        }
        val expectedHash = fileSpec.sha256?.trim()?.lowercase()
        if (!expectedHash.isNullOrEmpty()) {
            val actualHash = sha256Hex(partFile)
            if (actualHash != expectedHash) {
                partFile.delete()
                throw ModelDownloadException(
                    "SHA-256 mismatch for ${fileSpec.relativePath}: expected $expectedHash, got $actualHash",
                )
            }
        }
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
    }

    private fun isExistingFileValid(file: File, spec: ModelFileSpec): Boolean {
        if (!file.exists()) return false
        if (spec.sizeBytes > 0L && file.length() != spec.sizeBytes) return false
        val expectedHash = spec.sha256?.trim()?.lowercase()
        if (!expectedHash.isNullOrEmpty()) {
            return sha256Hex(file) == expectedHash
        }
        return true
    }

    private fun progress(
        modelId: ModelId,
        bytesRead: Long,
        totalBytes: Long,
        startedAtMs: Long,
        nowMs: Long,
    ): ModelDownloadProgress {
        val elapsedMs = (nowMs - startedAtMs).coerceAtLeast(1L)
        val speedBps = (bytesRead * 1_000L) / elapsedMs
        return ModelDownloadProgress(
            modelId = modelId,
            bytesRead = bytesRead,
            totalBytes = maxOf(totalBytes, bytesRead),
            speedBps = speedBps,
        )
    }

    companion object {
        const val READY_MARKER_FILE = ".ready"
        private const val BUFFER_SIZE_BYTES = 64 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS = 100L

        internal fun sanitizeRelativePath(relativePath: String): String {
            val normalized = relativePath.replace('\\', '/').trimStart('/')
            require(normalized.isNotEmpty()) { "Empty model file path" }
            val segments = normalized.split('/')
            require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
                "Unsafe model file path: $relativePath"
            }
            return segments.joinToString("/")
        }

        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

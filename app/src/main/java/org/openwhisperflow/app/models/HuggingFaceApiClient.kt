package org.openwhisperflow.app.models

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.Quantization

data class RateLimitNotice(
    val retryAfterMs: Long,
    val retryAtMs: Long,
    val remainingRequests: Int? = null,
    val showingStaleCache: Boolean = false,
    val message: String,
)

data class HfModelSummary(
    val repoId: String,
    val downloads: Long,
    val likes: Long,
    val tags: List<String>,
    val pipelineTag: String?,
    val lastModified: String?,
)

data class HfRepoFile(
    val path: String,
    val sizeBytes: Long,
    val sha256: String?,
    val role: FileRole,
    val quantization: Quantization,
)

data class HfModelPage(
    val items: List<HfModelSummary>,
    val nextCursorUrl: String?,
    val fromCache: Boolean,
    val isStale: Boolean,
    val rateLimitNotice: RateLimitNotice? = null,
)

sealed interface HfResult<out T> {
    data class Success<T>(
        val data: T,
        val fromCache: Boolean,
        val isStale: Boolean = false,
        val rateLimitNotice: RateLimitNotice? = null,
    ) : HfResult<T>

    data class RateLimited<T>(
        val notice: RateLimitNotice,
        val staleData: T? = null,
    ) : HfResult<T>

    data class Error(
        val message: String,
        val cause: Throwable? = null,
    ) : HfResult<Nothing>
}

class HuggingFaceApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val cacheDir: File,
    private val tokenStore: TokenStore = InMemoryTokenStore(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val clock: MonotonicClock = MonotonicClock { System.currentTimeMillis() },
) {
    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val _rateLimitNotice = MutableStateFlow<RateLimitNotice?>(null)
    val rateLimitNotice: StateFlow<RateLimitNotice?> = _rateLimitNotice.asStateFlow()

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    @Volatile
    private var lastRemainingRequests: Int? = null

    suspend fun browseModels(
        query: String? = null,
        cursorUrl: String? = null,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): HfResult<HfModelPage> = withContext(Dispatchers.IO) {
        val url = resolveBrowseUrl(query, cursorUrl, limit)
            ?: return@withContext HfResult.Error("Invalid Hugging Face pagination URL")
        fetchCached(url) { entry, fromCache, isStale, notice ->
            val dtos = ModelHubJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(HfModelApiDto.serializer()),
                entry.body,
            )
            val summaries = dtos.filter { it.id.isNotBlank() }.map {
                HfModelSummary(
                    repoId = it.id,
                    downloads = it.downloads,
                    likes = it.likes,
                    tags = it.tags,
                    pipelineTag = it.pipeline_tag,
                    lastModified = it.lastModified,
                )
            }
            HfModelPage(
                items = summaries,
                nextCursorUrl = entry.nextPageUrl,
                fromCache = fromCache,
                isStale = isStale,
                rateLimitNotice = notice,
            )
        }
    }

    suspend fun listRepoFiles(repoId: String): HfResult<List<HfRepoFile>> = withContext(Dispatchers.IO) {
        val cleanRepoId = repoId.trim().trim('/')
        if (!isValidRepoId(cleanRepoId)) {
            return@withContext HfResult.Error("Invalid Hugging Face repository ID: $repoId")
        }
        val url = "$normalizedBaseUrl/api/models/$cleanRepoId/tree/main"
        fetchCached(url) { entry, _, _, _ ->
            val dtos = ModelHubJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(HfTreeEntryDto.serializer()),
                entry.body,
            )
            dtos.filter { it.type == "file" && it.path.isNotBlank() }.map { dto ->
                val name = dto.path.substringAfterLast('/')
                HfRepoFile(
                    path = dto.path,
                    sizeBytes = dto.lfs?.size ?: dto.size,
                    sha256 = dto.lfs?.oid,
                    role = LocalModelImporter.classifyFileRole(name),
                    quantization = LocalModelImporter.detectQuantization(listOf(name)),
                )
            }
        }
    }

    fun buildModelSpec(summary: HfModelSummary, files: List<HfRepoFile>): ModelSpec? {
        val modelFiles = files.filter { file ->
            val lower = file.path.lowercase(Locale.US)
            lower.endsWith(".onnx") || lower.endsWith(".onnx.data") || lower.endsWith("tokens.txt")
        }
        val preferredFiles = selectPreferredQuantFiles(modelFiles)
        val inspection = LocalModelImporter.inspectFiles(
            fileNames = preferredFiles.map { it.path },
            dirNameHint = summary.repoId,
        )
        val valid = when (inspection) {
            is ModelInspectionResult.Valid -> inspection
            else -> return null
        }
        val compatError = OnnxRuntimeCompatibility.incompatibilityReason(
            fileNames = valid.files,
            quantization = valid.quantization,
            repoOrDirHint = summary.repoId,
        )
        if (compatError != null) return null
        val selectedByName = preferredFiles.associateBy { it.path }
        val fileSpecs = valid.files.mapNotNull { name ->
            val repoFile = selectedByName[name] ?: return@mapNotNull null
            ModelFileSpec(
                relativePath = repoFile.path,
                sizeBytes = repoFile.sizeBytes,
                sha256 = repoFile.sha256,
                role = repoFile.role,
            )
        }
        val totalBytes = fileSpecs.sumOf { it.sizeBytes }
        val modelId = sanitizeModelId(summary.repoId)
        val langs = summary.tags.filter { it.length == 2 && it.all(Char::isLetter) }.distinct().ifEmpty { listOf("multi") }
        return ModelSpec(
            id = ModelId(modelId),
            displayName = summary.repoId.substringAfterLast('/'),
            repoId = summary.repoId,
            engineKind = valid.engineKind,
            quantization = valid.quantization,
            languages = langs,
            totalSizeBytes = totalBytes,
            license = summary.tags.firstOrNull { it.startsWith("license:") }?.removePrefix("license:") ?: "unknown",
            origin = ModelOrigin.HF_BROWSED,
            streaming = valid.engineKind == EngineKind.ONLINE_TRANSDUCER,
            files = fileSpecs,
            tagline = "Hugging Face community ONNX model · ${summary.downloads} downloads",
            recommended = false,
        )
    }

    private fun selectPreferredQuantFiles(files: List<HfRepoFile>): List<HfRepoFile> {
        val hasInt8 = files.any { it.quantization == Quantization.INT8 }
        val hasInt4 = files.any { it.quantization == Quantization.INT4 }
        val hasExternalData = files.any { it.path.lowercase(Locale.US).endsWith(".onnx.data") }
        return when {
            hasInt8 -> files.filter {
                it.quantization == Quantization.INT8 || it.quantization == Quantization.UNKNOWN
            }
            hasInt4 && !hasExternalData -> files.filter {
                it.quantization == Quantization.INT4 || it.quantization == Quantization.UNKNOWN
            }
            else -> files
        }
    }

    private fun <T> fetchCached(
        url: String,
        decode: (CachedHttpEntryDto, fromCache: Boolean, isStale: Boolean, notice: RateLimitNotice?) -> T,
    ): HfResult<T> {
        val nowMs = clock.nowMs()
        val cached = readCache(url)

        if (cached != null && nowMs - cached.cachedAtMs < cacheTtlMs) {
            clearExpiredNotice(nowMs)
            return runCatching { decode(cached, true, false, null) }
                .fold(
                    onSuccess = { HfResult.Success(it, fromCache = true) },
                    onFailure = { HfResult.Error("Failed to parse cached Hugging Face response", it) },
                )
        }

        if (nowMs < rateLimitedUntilMs) {
            val remainingMs = (rateLimitedUntilMs - nowMs).coerceAtLeast(0L)
            val notice = buildRateLimitNotice(
                retryAfterMs = remainingMs,
                retryAtMs = rateLimitedUntilMs,
                remainingRequests = lastRemainingRequests,
                showingStaleCache = cached != null,
            )
            _rateLimitNotice.value = notice
            val staleData = cached?.let { runCatching { decode(it, true, true, notice) }.getOrNull() }
            return HfResult.RateLimited(notice = notice, staleData = staleData)
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
        tokenStore.getToken()?.let { token ->
            requestBuilder.header("Authorization", "Bearer $token")
        }
        cached?.etag?.let { etag ->
            requestBuilder.header("If-None-Match", etag)
        }

        return try {
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val remainingFromHeader = parseRemainingFromRateLimit(response.header("ratelimit"))
                if (remainingFromHeader != null) {
                    lastRemainingRequests = remainingFromHeader
                }

                when {
                    response.code == 304 && cached != null -> {
                        val refreshed = cached.copy(
                            etag = response.header("ETag") ?: cached.etag,
                            cachedAtMs = nowMs,
                        )
                        writeCache(refreshed)
                        clearExpiredNotice(nowMs)
                        val parsed = decode(refreshed, true, false, null)
                        HfResult.Success(parsed, fromCache = true, isStale = false)
                    }

                    response.code == 429 -> {
                        val (retryAfterMs, remaining) = parseRateLimitHeaders(
                            retryAfterHeader = response.header("Retry-After"),
                            rateLimitHeader = response.header("ratelimit"),
                            nowMs = nowMs,
                        )
                        val retryAtMs = nowMs + retryAfterMs
                        rateLimitedUntilMs = retryAtMs
                        if (remaining != null) lastRemainingRequests = remaining
                        val notice = buildRateLimitNotice(
                            retryAfterMs = retryAfterMs,
                            retryAtMs = retryAtMs,
                            remainingRequests = lastRemainingRequests,
                            showingStaleCache = cached != null,
                        )
                        _rateLimitNotice.value = notice
                        val staleData = cached?.let { runCatching { decode(it, true, true, notice) }.getOrNull() }
                        HfResult.RateLimited(notice = notice, staleData = staleData)
                    }

                    response.isSuccessful -> {
                        val body = response.body?.string().orEmpty()
                        val entry = CachedHttpEntryDto(
                            url = url,
                            body = body,
                            etag = response.header("ETag"),
                            nextPageUrl = parseLinkNext(response.header("Link"), normalizedBaseUrl),
                            cachedAtMs = nowMs,
                        )
                        writeCache(entry)
                        clearExpiredNotice(nowMs)
                        val parsed = decode(entry, false, false, null)
                        HfResult.Success(parsed, fromCache = false)
                    }

                    else -> {
                        val message = "Hugging Face API returned HTTP ${response.code}"
                        if (cached != null) {
                            val staleData = runCatching { decode(cached, true, true, null) }.getOrNull()
                            if (staleData != null) {
                                return HfResult.Success(staleData, fromCache = true, isStale = true)
                            }
                        }
                        HfResult.Error(message)
                    }
                }
            }
        } catch (e: IOException) {
            if (cached != null) {
                val staleData = runCatching { decode(cached, true, true, null) }.getOrNull()
                if (staleData != null) {
                    return HfResult.Success(staleData, fromCache = true, isStale = true)
                }
            }
            HfResult.Error("Network error while reaching Hugging Face: ${e.message ?: "offline"}", e)
        } catch (e: Exception) {
            HfResult.Error("Unexpected error parsing Hugging Face response: ${e.message}", e)
        }
    }

    private fun clearExpiredNotice(nowMs: Long) {
        if (nowMs >= rateLimitedUntilMs) {
            rateLimitedUntilMs = 0L
            _rateLimitNotice.value = null
        }
    }

    private fun resolveBrowseUrl(query: String?, cursorUrl: String?, limit: Int): String? {
        if (!cursorUrl.isNullOrBlank()) {
            val baseHttpUrl = normalizedBaseUrl.toHttpUrlOrNull() ?: return null
            val resolved = if (cursorUrl.startsWith("http://") || cursorUrl.startsWith("https://")) {
                cursorUrl.toHttpUrlOrNull()
            } else {
                baseHttpUrl.resolve(cursorUrl)
            } ?: return null
            if (resolved.host != baseHttpUrl.host || resolved.port != baseHttpUrl.port) return null
            return resolved.toString()
        }

        val builder = ("$normalizedBaseUrl/api/models").toHttpUrlOrNull()?.newBuilder() ?: return null
        builder.addQueryParameter("pipeline_tag", "automatic-speech-recognition")
        builder.addQueryParameter("filter", "onnx")
        builder.addQueryParameter("sort", "downloads")
        builder.addQueryParameter("direction", "-1")
        builder.addQueryParameter("limit", limit.coerceIn(1, 50).toString())
        val trimmedQuery = query?.trim()
        if (!trimmedQuery.isNullOrEmpty()) {
            builder.addQueryParameter("search", trimmedQuery)
        }
        return builder.build().toString()
    }

    private fun cacheFileFor(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val key = digest.joinToString("") { "%02x".format(it) }
        return File(cacheDir, "$key.json")
    }

    private fun readCache(url: String): CachedHttpEntryDto? {
        val file = cacheFileFor(url)
        if (!file.exists()) return null
        return runCatching {
            ModelHubJson.decodeFromString(CachedHttpEntryDto.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeCache(entry: CachedHttpEntryDto) {
        runCatching {
            cacheDir.mkdirs()
            val target = cacheFileFor(entry.url)
            val tmp = File(cacheDir, "${target.name}.tmp")
            tmp.writeText(ModelHubJson.encodeToString(CachedHttpEntryDto.serializer(), entry), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun buildRateLimitNotice(
        retryAfterMs: Long,
        retryAtMs: Long,
        remainingRequests: Int?,
        showingStaleCache: Boolean,
    ): RateLimitNotice {
        val seconds = ((retryAfterMs + 999L) / 1_000L).coerceAtLeast(1L)
        val suffix = if (showingStaleCache) " · showing cached results" else ""
        return RateLimitNotice(
            retryAfterMs = retryAfterMs,
            retryAtMs = retryAtMs,
            remainingRequests = remainingRequests,
            showingStaleCache = showingStaleCache,
            message = "Rate limit reached — retrying in ${seconds}s$suffix",
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://huggingface.co"
        const val DEFAULT_CACHE_TTL_MS = 15 * 60 * 1_000L
        const val DEFAULT_PAGE_LIMIT = 20
        const val DEFAULT_RETRY_AFTER_MS = 60_000L
        const val USER_AGENT = "OpenWhisperFlow-Android/0.1"

        private val NEXT_LINK_REGEX = Regex("""<([^>]+)>\s*;\s*rel\s*=\s*"?next"?""", RegexOption.IGNORE_CASE)
        private val REMAINING_REGEX = Regex(""";\s*r\s*=\s*(\d+)""")
        private val RESET_SECONDS_REGEX = Regex(""";\s*t\s*=\s*(\d+)""")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(true)
            .build()

        internal fun parseLinkNext(linkHeader: String?, baseUrl: String): String? {
            if (linkHeader.isNullOrBlank()) return null
            val match = NEXT_LINK_REGEX.find(linkHeader) ?: return null
            val raw = match.groupValues[1].trim()
            val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return raw
            val resolved: HttpUrl = if (raw.startsWith("http://") || raw.startsWith("https://")) {
                raw.toHttpUrlOrNull() ?: return null
            } else {
                baseHttpUrl.resolve(raw) ?: return null
            }
            return resolved.toString()
        }

        internal fun parseRemainingFromRateLimit(rateLimitHeader: String?): Int? {
            if (rateLimitHeader.isNullOrBlank()) return null
            return REMAINING_REGEX.find(rateLimitHeader)?.groupValues?.get(1)?.toIntOrNull()
        }

        internal fun parseRateLimitHeaders(
            retryAfterHeader: String?,
            rateLimitHeader: String?,
            nowMs: Long,
        ): Pair<Long, Int?> {
            val remaining = parseRemainingFromRateLimit(rateLimitHeader)
            val fromRetryAfter = retryAfterHeader?.trim()?.let { value ->
                value.toLongOrNull()?.let { it.coerceAtLeast(1L) * 1_000L }
                    ?: runCatching {
                        val parsedMs = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toInstant()
                            .toEpochMilli()
                        (parsedMs - nowMs).coerceAtLeast(1_000L)
                    }.getOrNull()
            }
            val fromRateLimit = rateLimitHeader?.let {
                RESET_SECONDS_REGEX.find(it)?.groupValues?.get(1)?.toLongOrNull()?.coerceAtLeast(1L)?.times(1_000L)
            }
            return (fromRetryAfter ?: fromRateLimit ?: DEFAULT_RETRY_AFTER_MS) to remaining
        }

        private fun isValidRepoId(repoId: String): Boolean {
            if (repoId.isEmpty() || repoId.contains("..")) return false
            val parts = repoId.split('/')
            return parts.size == 2 && parts.all { it.isNotBlank() }
        }

        private fun sanitizeModelId(repoId: String): String =
            "hf-" + repoId.lowercase(Locale.US).replace(Regex("[^a-z0-9._-]+"), "-").trim('-')
    }
}

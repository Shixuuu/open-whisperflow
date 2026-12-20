package org.openwhisperflow.app.models

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

@Serializable
data class CatalogDocumentDto(
    val version: Int = 1,
    val defaultModelId: String = DEFAULT_CURATED_MODEL_ID,
    val models: List<ModelSpecDto> = emptyList(),
)

@Serializable
data class ModelFileSpecDto(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    val role: FileRole = FileRole.OTHER,
)

@Serializable
data class ModelSpecDto(
    val id: String,
    val displayName: String,
    val repoId: String,
    val engineKind: EngineKind,
    val quantization: Quantization,
    val languages: List<String>,
    val totalSizeBytes: Long,
    val license: String,
    val origin: ModelOrigin,
    val streaming: Boolean,
    val files: List<ModelFileSpecDto>,
    val tagline: String,
    val recommended: Boolean = false,
)

@Serializable
data class RegistryRecordDto(
    val spec: ModelSpecDto,
    val localDirPath: String,
    val installedAtMs: Long,
)

@Serializable
data class RegistryDocumentDto(
    val version: Int = 1,
    val activeModelId: String? = null,
    val installed: List<RegistryRecordDto> = emptyList(),
)

@Serializable
internal data class CachedHttpEntryDto(
    val url: String,
    val body: String,
    val etag: String? = null,
    val nextPageUrl: String? = null,
    val cachedAtMs: Long,
)

@Serializable
internal data class HfModelApiDto(
    val id: String = "",
    val downloads: Long = 0L,
    val likes: Long = 0L,
    val tags: List<String> = emptyList(),
    val pipeline_tag: String? = null,
    val lastModified: String? = null,
)

@Serializable
internal data class HfLfsDto(
    val oid: String? = null,
    val size: Long? = null,
)

@Serializable
internal data class HfTreeEntryDto(
    val type: String = "",
    val path: String = "",
    val size: Long = 0L,
    val lfs: HfLfsDto? = null,
)

const val DEFAULT_CURATED_MODEL_ID = "cohere-nano-int8-official"
const val CATALOG_ASSET_NAME = "catalog.json"

internal val ModelHubJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun ModelFileSpecDto.toDomain(): ModelFileSpec = ModelFileSpec(
    relativePath = relativePath,
    sizeBytes = sizeBytes,
    sha256 = sha256,
    role = role,
)

fun ModelFileSpec.toDto(): ModelFileSpecDto = ModelFileSpecDto(
    relativePath = relativePath,
    sizeBytes = sizeBytes,
    sha256 = sha256,
    role = role,
)

fun ModelSpecDto.toDomain(): ModelSpec = ModelSpec(
    id = ModelId(id),
    displayName = displayName,
    repoId = repoId,
    engineKind = engineKind,
    quantization = quantization,
    languages = languages,
    totalSizeBytes = totalSizeBytes,
    license = license,
    origin = origin,
    streaming = streaming,
    files = files.map { it.toDomain() },
    tagline = tagline,
    recommended = recommended,
)

fun ModelSpec.toDto(): ModelSpecDto = ModelSpecDto(
    id = id.value,
    displayName = displayName,
    repoId = repoId,
    engineKind = engineKind,
    quantization = quantization,
    languages = languages,
    totalSizeBytes = totalSizeBytes,
    license = license,
    origin = origin,
    streaming = streaming,
    files = files.map { it.toDto() },
    tagline = tagline,
    recommended = recommended,
)

object BundledCatalogLoader {
    fun parse(jsonText: String): List<ModelSpec> {
        val doc = ModelHubJson.decodeFromString(CatalogDocumentDto.serializer(), jsonText)
        return doc.models.map { it.toDomain() }
    }

    fun loadFromAssets(assets: AssetManager, assetName: String = CATALOG_ASSET_NAME): List<ModelSpec> {
        val raw = assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return parse(raw)
    }
}

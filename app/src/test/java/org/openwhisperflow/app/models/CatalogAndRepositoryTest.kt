package org.openwhisperflow.app.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.InstalledModelState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.Quantization
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogAndRepositoryTest {
    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "repo-test-${System.nanoTime()}").apply { mkdirs() }
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun curatedCatalogLoadsOfflineWithZeroNetworkCallsAndExpectedModels() = runTest {
        val downloader = ModelDownloader(baseUrl = server.url("/").toString())
        val repo = DefaultModelRepository(
            context = context,
            downloader = downloader,
            modelsRootDir = tempDir,
            bundledDefaultModel = false,
        )

        val models = repo.loadCatalog()

        assertEquals(0, server.requestCount)
        assertTrue(models.size >= 7)

        val recommended = models.first { it.recommended }
        assertEquals("cohere-nano-int8-official", recommended.id.value)
        assertEquals("csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8", recommended.repoId)
        assertEquals(EngineKind.OFFLINE_COHERE, recommended.engineKind)
        assertEquals(Quantization.INT8, recommended.quantization)
        assertEquals(14, recommended.languages.size)
        assertTrue(recommended.files.none { it.relativePath.endsWith(".onnx.data") })
        assertTrue(recommended.files.any { it.relativePath == "cohere-encoder.int8.onnx" && !it.sha256.isNullOrBlank() })
        assertTrue(recommended.files.any { it.relativePath == "cohere-decoder.int8.onnx" && !it.sha256.isNullOrBlank() })
        assertTrue(recommended.files.any { it.relativePath == "tokens.txt" && !it.sha256.isNullOrBlank() })

        val repoIds = models.map { it.repoId }.toSet()
        assertFalse("Crashing Sporer int4 must not appear in catalog", "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-moonshine-tiny-en-int8" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8" in repoIds)
        assertTrue("csukuangfj/sherpa-onnx-whisper-tiny.en" in repoIds)

        models.forEach { model ->
            assertFalse("XTTS must never appear in catalog", model.repoId.contains("XTTS", ignoreCase = true))
            assertTrue(model.files.isNotEmpty())
            assertTrue(model.totalSizeBytes > 0L)
        }
        assertNull(repo.activeModelId.value)
    }

    @Test
    fun repositoryDownloadsPersistsRegistryAndRestoresActiveModel() = runTest {
        val tokensBytes = "a 0\nb 1\n".toByteArray(Charsets.UTF_8)
        val modelBytes = byteArrayOf(1, 2, 3, 4, 5)
        server.enqueue(MockResponse().setBody(okio.Buffer().write(modelBytes)))
        server.enqueue(MockResponse().setBody(okio.Buffer().write(tokensBytes)))

        val downloader = ModelDownloader(baseUrl = server.url("/").toString())
        val repo = DefaultModelRepository(
            context = context,
            downloader = downloader,
            modelsRootDir = tempDir,
            bundledDefaultModel = false,
        )
        repo.loadCatalog()

        val testSpec = repo.curatedModels.value.first { it.id.value == "sensevoice-multi" }.copy(
            id = ModelId("custom-tiny-test"),
            totalSizeBytes = (modelBytes.size + tokensBytes.size).toLong(),
            files = listOf(
                org.openwhisperflow.app.core.ModelFileSpec("model.int8.onnx", modelBytes.size.toLong(), null, org.openwhisperflow.app.core.FileRole.MODEL),
                org.openwhisperflow.app.core.ModelFileSpec("tokens.txt", tokensBytes.size.toLong(), null, org.openwhisperflow.app.core.FileRole.TOKENS),
            ),
        )
        repo.registerRemoteModel(testSpec)

        val updates = repo.download(testSpec.id).toList()
        assertTrue(updates.isNotEmpty())
        assertTrue(repo.installedStates.value[testSpec.id] is InstalledModelState.Ready)
        assertEquals(testSpec.id, repo.activeModelId.value)
        assertTrue(File(tempDir, DefaultModelRepository.REGISTRY_FILE_NAME).exists())

        val reloaded = DefaultModelRepository(
            context = context,
            downloader = downloader,
            modelsRootDir = tempDir,
            bundledDefaultModel = false,
        )
        reloaded.loadCatalog()
        assertEquals(testSpec.id, reloaded.activeModelId.value)
        assertNotNull(reloaded.getLocalDir(testSpec.id))

        reloaded.removeModel(testSpec.id)
        assertEquals(InstalledModelState.NotInstalled, reloaded.installedStates.value[testSpec.id])
        assertNull(reloaded.activeModelId.value)
    }

    @Test
    fun loadCatalogQuarantinesLegacyCrashingInt4AndMigratesActiveModel() = runTest {
        val badDir = File(tempDir, "cohere-nano-int4").apply { mkdirs() }
        File(badDir, ModelDownloader.READY_MARKER_FILE).writeText("ready\n")
        File(badDir, "encoder.onnx").writeText("stub")

        val safeDir = File(tempDir, "sensevoice-multi").apply { mkdirs() }
        File(safeDir, ModelDownloader.READY_MARKER_FILE).writeText("ready\n")
        File(safeDir, "model.int8.onnx").writeText("stub")
        File(safeDir, "tokens.txt").writeText("a 0\n")

        val legacyRegistry = """
            {
              "version": 1,
              "activeModelId": "cohere-nano-int4",
              "installed": [
                {
                  "spec": {
                    "id": "cohere-nano-int4",
                    "displayName": "Cohere Transcribe 2.0 Nano (int4)",
                    "repoId": "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4",
                    "engineKind": "OFFLINE_COHERE",
                    "quantization": "INT4",
                    "languages": ["en"],
                    "totalSizeBytes": 479912093,
                    "license": "Apache-2.0",
                    "origin": "CURATED_REMOTE",
                    "streaming": false,
                    "files": [
                      {"relativePath": "encoder.onnx", "sizeBytes": 100, "role": "ENCODER"},
                      {"relativePath": "encoder.onnx.data", "sizeBytes": 200, "role": "EXTERNAL_DATA"}
                    ],
                    "tagline": "legacy"
                  },
                  "localDirPath": "${badDir.absolutePath.replace("\\", "\\\\")}",
                  "installedAtMs": 1000
                },
                {
                  "spec": {
                    "id": "sensevoice-multi",
                    "displayName": "SenseVoice Multi (int8)",
                    "repoId": "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
                    "engineKind": "OFFLINE_SENSE_VOICE",
                    "quantization": "INT8",
                    "languages": ["zh", "en"],
                    "totalSizeBytes": 239549735,
                    "license": "Apache-2.0",
                    "origin": "CURATED_REMOTE",
                    "streaming": false,
                    "files": [
                      {"relativePath": "model.int8.onnx", "sizeBytes": 100, "role": "MODEL"},
                      {"relativePath": "tokens.txt", "sizeBytes": 10, "role": "TOKENS"}
                    ],
                    "tagline": "safe"
                  },
                  "localDirPath": "${safeDir.absolutePath.replace("\\", "\\\\")}",
                  "installedAtMs": 2000
                }
              ]
            }
        """.trimIndent()
        File(tempDir, DefaultModelRepository.REGISTRY_FILE_NAME).writeText(legacyRegistry)

        val downloader = ModelDownloader(baseUrl = server.url("/").toString())
        val repo = DefaultModelRepository(
            context = context,
            downloader = downloader,
            modelsRootDir = tempDir,
            bundledDefaultModel = false,
        )
        repo.loadCatalog()

        assertFalse("Legacy crashing int4 directory must be deleted", badDir.exists())
        assertFalse(repo.installedStates.value.containsKey(ModelId("cohere-nano-int4")))
        assertEquals(ModelId("sensevoice-multi"), repo.activeModelId.value)
        val persisted = File(tempDir, DefaultModelRepository.REGISTRY_FILE_NAME).readText()
        assertFalse(persisted.contains("cohere-nano-int4"))
    }

    @Test
    fun encryptedTokenStoreFallsBackCleanlyAndPersistsInTests() {
        val store = EncryptedTokenStore(context, prefsName = "token_test_${System.nanoTime()}")
        assertNull(store.getToken())
        store.setToken("  hf_test_12345  ")
        assertEquals("hf_test_12345", store.getToken())
        store.clearToken()
        assertNull(store.getToken())
    }
}

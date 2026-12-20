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
        assertEquals("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4", recommended.repoId)
        assertEquals(EngineKind.OFFLINE_COHERE, recommended.engineKind)
        assertEquals(Quantization.INT4, recommended.quantization)
        assertEquals(14, recommended.languages.size)
        assertTrue(recommended.files.any { it.relativePath == "encoder.onnx.data" && !it.sha256.isNullOrBlank() })
        assertTrue(recommended.files.any { it.relativePath == "tokens.txt" && !it.sha256.isNullOrBlank() })

        val repoIds = models.map { it.repoId }.toSet()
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
    fun encryptedTokenStoreFallsBackCleanlyAndPersistsInTests() {
        val store = EncryptedTokenStore(context, prefsName = "token_test_${System.nanoTime()}")
        assertNull(store.getToken())
        store.setToken("  hf_test_12345  ")
        assertEquals("hf_test_12345", store.getToken())
        store.clearToken()
        assertNull(store.getToken())
    }
}

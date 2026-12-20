package org.openwhisperflow.app.models

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.FileRole
import org.openwhisperflow.app.core.ModelFileSpec
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.ModelOrigin
import org.openwhisperflow.app.core.ModelSpec
import org.openwhisperflow.app.core.Quantization

class ModelDownloaderTest {
    private lateinit var server: MockWebServer
    private lateinit var targetDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        targetDir = Files.createTempDirectory("downloader-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        targetDir.deleteRecursively()
    }

    @Test
    fun resumesPartialDownloadWithHttpRangeAndVerifiesSha256() = runTest {
        val fullContent = "Hello Open WhisperFlow resumable ONNX model bytes!".toByteArray(Charsets.UTF_8)
        val splitPoint = 18
        val partFile = File(targetDir, "model.int8.onnx.part")
        partFile.writeBytes(fullContent.copyOfRange(0, splitPoint))

        val expectedSha = sha256(fullContent)
        val remaining = fullContent.copyOfRange(splitPoint, fullContent.size)

        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $splitPoint-${fullContent.size - 1}/${fullContent.size}")
                .setBody(Buffer().write(remaining)),
        )

        val spec = ModelSpec(
            id = ModelId("test-resume"),
            displayName = "Test Resume",
            repoId = "org/repo",
            engineKind = EngineKind.OFFLINE_SENSE_VOICE,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = fullContent.size.toLong(),
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec("model.int8.onnx", fullContent.size.toLong(), expectedSha, FileRole.MODEL),
            ),
            tagline = "Test",
        )

        val downloader = ModelDownloader(baseUrl = server.url("/").toString())
        val progress = downloader.download(spec, targetDir).toList()

        val req = server.takeRequest()
        assertEquals("bytes=$splitPoint-", req.getHeader("Range"))
        assertEquals("/org/repo/resolve/main/model.int8.onnx", req.path)
        assertTrue(progress.last().bytesRead == fullContent.size.toLong())
        assertEquals(1f, progress.last().fraction, 0.001f)

        assertFalse(partFile.exists())
        val finalFile = File(targetDir, "model.int8.onnx")
        assertTrue(finalFile.exists())
        assertArrayEquals(fullContent, finalFile.readBytes())
        assertTrue(File(targetDir, ModelDownloader.READY_MARKER_FILE).exists())
    }

    @Test
    fun sha256MismatchDeletesCorruptFileAndNeverMarksReady() = runTest {
        val payload = "corrupted-payload".toByteArray(Charsets.UTF_8)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val spec = ModelSpec(
            id = ModelId("test-bad-hash"),
            displayName = "Bad Hash",
            repoId = "org/repo",
            engineKind = EngineKind.OFFLINE_SENSE_VOICE,
            quantization = Quantization.INT8,
            languages = listOf("en"),
            totalSizeBytes = payload.size.toLong(),
            license = "Apache-2.0",
            origin = ModelOrigin.CURATED_REMOTE,
            streaming = false,
            files = listOf(
                ModelFileSpec(
                    relativePath = "model.int8.onnx",
                    sizeBytes = payload.size.toLong(),
                    sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
                    role = FileRole.MODEL,
                ),
            ),
            tagline = "Test",
        )

        val downloader = ModelDownloader(baseUrl = server.url("/").toString())
        val failure = runCatching { downloader.download(spec, targetDir).toList() }.exceptionOrNull()

        assertTrue(failure is ModelDownloadException)
        assertFalse(File(targetDir, "model.int8.onnx").exists())
        assertFalse(File(targetDir, "model.int8.onnx.part").exists())
        assertFalse(File(targetDir, ModelDownloader.READY_MARKER_FILE).exists())
    }

    @Test(expected = IllegalArgumentException::class)
    fun pathTraversalIsRejected() {
        ModelDownloader.sanitizeRelativePath("../escape/model.onnx")
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

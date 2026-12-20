package org.openwhisperflow.app.models

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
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
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.Quantization

class HuggingFaceApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var cacheDir: File
    private val nowMs = AtomicLong(1_000_000L)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cacheDir = Files.createTempDirectory("hf-cache-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        cacheDir.deleteRecursively()
    }

    @Test
    fun browseUsesRequiredFiltersParsesLinkPaginationAndAttachesToken() = runTest {
        val page1Body = """
            [{"id":"Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4","downloads":1200,"likes":42,"tags":["onnx","en","license:apache-2.0"],"pipeline_tag":"automatic-speech-recognition"}]
        """.trimIndent()
        val page2Body = """
            [{"id":"csukuangfj/sherpa-onnx-whisper-tiny.en","downloads":900,"likes":30,"tags":["onnx","en"],"pipeline_tag":"automatic-speech-recognition"}]
        """.trimIndent()

        val nextUrl = server.url("/api/models?pipeline_tag=automatic-speech-recognition&filter=onnx&cursor=abc123").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "W/\"v1\"")
                .setHeader("Link", "<$nextUrl>; rel=\"next\"")
                .setBody(page1Body),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(page2Body))

        val client = HuggingFaceApiClient(
            cacheDir = cacheDir,
            tokenStore = InMemoryTokenStore("hf_secret_token"),
            baseUrl = server.url("/").toString(),
            clock = { nowMs.get() },
        )

        val first = client.browseModels(query = "cohere", limit = 20) as HfResult.Success
        assertFalse(first.fromCache)
        assertEquals(1, first.data.items.size)
        assertEquals(nextUrl, first.data.nextCursorUrl)

        val req1 = server.takeRequest()
        assertEquals("Bearer hf_secret_token", req1.getHeader("Authorization"))
        val url1 = req1.requestUrl!!
        assertEquals("automatic-speech-recognition", url1.queryParameter("pipeline_tag"))
        assertEquals("onnx", url1.queryParameter("filter"))
        assertEquals("downloads", url1.queryParameter("sort"))
        assertEquals("-1", url1.queryParameter("direction"))
        assertEquals("20", url1.queryParameter("limit"))
        assertEquals("cohere", url1.queryParameter("search"))

        val second = client.browseModels(cursorUrl = first.data.nextCursorUrl) as HfResult.Success
        assertEquals("csukuangfj/sherpa-onnx-whisper-tiny.en", second.data.items.single().repoId)
        val req2 = server.takeRequest()
        assertEquals("abc123", req2.requestUrl!!.queryParameter("cursor"))
    }

    @Test
    fun cacheHitWithinTtlAndEtag304RefreshAvoidRedownloadingBody() = runTest {
        val body = """[{"id":"csukuangfj/sherpa-onnx-moonshine-tiny-en-int8","downloads":500,"likes":10,"tags":["onnx","en"]}]"""
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "W/\"etag-1\"")
                .setBody(body),
        )
        server.enqueue(MockResponse().setResponseCode(304).setHeader("ETag", "W/\"etag-1\""))

        val client = HuggingFaceApiClient(
            cacheDir = cacheDir,
            baseUrl = server.url("/").toString(),
            cacheTtlMs = 15 * 60 * 1_000L,
            clock = { nowMs.get() },
        )

        val res1 = client.browseModels() as HfResult.Success
        assertFalse(res1.fromCache)
        assertEquals(1, server.requestCount)

        nowMs.addAndGet(5 * 60 * 1_000L)
        val res2 = client.browseModels() as HfResult.Success
        assertTrue(res2.fromCache)
        assertEquals(1, server.requestCount)

        nowMs.addAndGet(11 * 60 * 1_000L)
        val res3 = client.browseModels() as HfResult.Success
        assertTrue(res3.fromCache)
        assertFalse(res3.isStale)
        assertEquals("csukuangfj/sherpa-onnx-moonshine-tiny-en-int8", res3.data.items.single().repoId)
        assertEquals(2, server.requestCount)
        server.takeRequest()
        val revalidation = server.takeRequest()
        assertEquals("W/\"etag-1\"", revalidation.getHeader("If-None-Match"))
    }

    @Test
    fun rateLimit429ServesStaleCacheAndFreezesCallsUntilRetryAfterExpires() = runTest {
        val body = """[{"id":"Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4","downloads":100,"likes":5,"tags":["onnx"]}]"""
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "W/\"e1\"")
                .setBody(body),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("Retry-After", "45")
                .setHeader("ratelimit", "\"api\";r=0;t=45"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val client = HuggingFaceApiClient(
            cacheDir = cacheDir,
            baseUrl = server.url("/").toString(),
            cacheTtlMs = 1_000L,
            clock = { nowMs.get() },
        )

        client.browseModels()
        nowMs.addAndGet(2_000L)

        val limited = client.browseModels() as HfResult.RateLimited
        assertTrue(limited.notice.showingStaleCache)
        assertEquals(45_000L, limited.notice.retryAfterMs)
        assertEquals(0, limited.notice.remainingRequests)
        assertNotNull(limited.staleData)
        assertEquals(1, limited.staleData!!.items.size)
        assertNotNull(client.rateLimitNotice.value)
        assertEquals(2, server.requestCount)

        nowMs.addAndGet(10_000L)
        val stillLimited = client.browseModels() as HfResult.RateLimited
        assertEquals(2, server.requestCount)
        assertTrue(stillLimited.notice.message.contains("35s"))

        nowMs.addAndGet(40_000L)
        val recovered = client.browseModels() as HfResult.Success
        assertEquals(3, server.requestCount)
        assertFalse(recovered.isStale)
        assertNull(client.rateLimitNotice.value)
    }

    @Test
    fun listRepoFilesBuildsSelfContainedInt8SpecAndRejectsCrashingInt4ExternalData() = runTest {
        val int8Tree = """
            [
              {"type":"file","path":"cohere-encoder.int8.onnx","size":700,"lfs":{"oid":"aaa","size":700}},
              {"type":"file","path":"cohere-decoder.int8.onnx","size":200,"lfs":{"oid":"bbb","size":200}},
              {"type":"file","path":"tokens.txt","size":50}
            ]
        """.trimIndent()
        val int4Tree = """
            [
              {"type":"file","path":"encoder.onnx","size":100,"lfs":{"oid":"aaa","size":100}},
              {"type":"file","path":"encoder.onnx.data","size":500,"lfs":{"oid":"bbb","size":500}},
              {"type":"file","path":"decoder.onnx","size":80,"lfs":{"oid":"ccc","size":80}},
              {"type":"file","path":"decoder.onnx.data","size":300,"lfs":{"oid":"ddd","size":300}},
              {"type":"file","path":"tokens.txt","size":50}
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(int8Tree))
        server.enqueue(MockResponse().setResponseCode(200).setBody(int4Tree))

        val client = HuggingFaceApiClient(
            cacheDir = cacheDir,
            baseUrl = server.url("/").toString(),
            clock = { nowMs.get() },
        )

        val int8Files = client.listRepoFiles("csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8") as HfResult.Success
        assertEquals(3, int8Files.data.size)
        val int8Summary = HfModelSummary(
            repoId = "csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
            downloads = 2500,
            likes = 77,
            tags = listOf("onnx", "en", "fr", "license:apache-2.0"),
            pipelineTag = "automatic-speech-recognition",
            lastModified = null,
        )
        val spec = client.buildModelSpec(int8Summary, int8Files.data)
        assertNotNull(spec)
        assertEquals(EngineKind.OFFLINE_COHERE, spec!!.engineKind)
        assertEquals(Quantization.INT8, spec.quantization)
        assertEquals("apache-2.0", spec.license)
        assertEquals(950L, spec.totalSizeBytes)

        val int4Files = client.listRepoFiles("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4") as HfResult.Success
        val int4Summary = int8Summary.copy(repoId = "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4")
        assertNull(client.buildModelSpec(int4Summary, int4Files.data))
    }
}

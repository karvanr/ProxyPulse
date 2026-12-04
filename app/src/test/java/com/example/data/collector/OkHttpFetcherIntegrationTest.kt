package com.example.data.collector

import com.example.domain.collector.CollectionError
import com.example.testing.LoopbackHttpServer
import com.example.testing.ScriptedResponse
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class OkHttpFetcherIntegrationTest {

    private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(RedirectLimitInterceptor(RedirectLimitInterceptor.DEFAULT_MAX_REDIRECTS))
        .build()

    @Test
    fun `oversized response with Content-Length returns PayloadTooLarge cleanly`() = runBlocking {
        val payload = ByteArray(4096) { 'A'.code.toByte() }
        LoopbackHttpServer {
            ScriptedResponse.Fixed(statusCode = 200, body = payload)
        }.use { server ->
            val fetcher = OkHttpFetcher(buildClient())
            val res = fetcher.fetchText(server.url("/big"), maxBytes = 1024L)
            assertEquals(HttpFetchResult.Failure(CollectionError.PayloadTooLarge), res)
        }
    }

    @Test
    fun `oversized chunked response WITHOUT Content-Length resumes strictly once and returns PayloadTooLarge`() = runBlocking {
        val chunks = List(8) { ByteArray(1024) { 'B'.code.toByte() } } // 8192 bytes total, no Content-Length
        LoopbackHttpServer {
            ScriptedResponse.Chunked(statusCode = 200, chunks = chunks)
        }.use { server ->
            val fetcher = OkHttpFetcher(buildClient())
            // Before the fix, return@use caused IllegalStateException("Already resumed") on chunked payloads
            val res = fetcher.fetchText(server.url("/chunked-big"), maxBytes = 2048L)
            assertEquals(HttpFetchResult.Failure(CollectionError.PayloadTooLarge), res)
        }
    }

    @Test
    fun `redirect chains of 5 pass while chains exceeding 5 return TooManyRedirects`() = runBlocking {
        LoopbackHttpServer { req ->
            when {
                req.path.startsWith("/ok/") -> {
                    val step = req.path.removePrefix("/ok/").toInt()
                    if (step < 5) {
                        ScriptedResponse.Fixed(
                            statusCode = 302,
                            reason = "Found",
                            headers = mapOf("Location" to "/ok/${step + 1}")
                        )
                    } else {
                        ScriptedResponse.Fixed(
                            statusCode = 200,
                            body = "ok-final".toByteArray(StandardCharsets.UTF_8)
                        )
                    }
                }
                req.path.startsWith("/fail/") -> {
                    val step = req.path.removePrefix("/fail/").toInt()
                    if (step < 6) {
                        ScriptedResponse.Fixed(
                            statusCode = 302,
                            reason = "Found",
                            headers = mapOf("Location" to "/fail/${step + 1}")
                        )
                    } else {
                        ScriptedResponse.Fixed(statusCode = 200, body = "too-late".toByteArray())
                    }
                }
                else -> ScriptedResponse.Fixed(statusCode = 404)
            }
        }.use { server ->
            val fetcher = OkHttpFetcher(buildClient())

            val okRes = fetcher.fetchText(server.url("/ok/0"), maxBytes = 10_000L)
            assertTrue("5 redirects should succeed, got $okRes", okRes is HttpFetchResult.Success)
            assertEquals("ok-final", (okRes as HttpFetchResult.Success).response.body)

            val failRes = fetcher.fetchText(server.url("/fail/0"), maxBytes = 10_000L)
            assertEquals(HttpFetchResult.Failure(CollectionError.TooManyRedirects), failRes)
        }
    }

    @Test
    fun `https-to-http non-loopback downgrade redirect is blocked`() = runBlocking {
        LoopbackHttpServer {
            ScriptedResponse.Fixed(
                statusCode = 302,
                reason = "Found",
                headers = mapOf("Location" to "http://insecure.example.com/sub.txt")
            )
        }.use { server ->
            val fetcher = OkHttpFetcher(buildClient())
            val res = fetcher.fetchText(server.url("/downgrade"), maxBytes = 10_000L)
            assertEquals(HttpFetchResult.Failure(CollectionError.CleartextHttpNotAllowed), res)
        }
    }

    @Test
    fun `handles HTTP 204, 200, and 500 status codes accurately`() = runBlocking {
        LoopbackHttpServer { req ->
            when (req.path) {
                "/204" -> ScriptedResponse.Fixed(statusCode = 204, reason = "No Content")
                "/200" -> ScriptedResponse.Fixed(statusCode = 200, body = "hello".toByteArray())
                "/500" -> ScriptedResponse.Fixed(statusCode = 500, reason = "Server Error")
                else -> ScriptedResponse.Fixed(statusCode = 404)
            }
        }.use { server ->
            val fetcher = OkHttpFetcher(buildClient())

            val r204 = fetcher.fetchText(server.url("/204"))
            assertTrue("204 should be Success, got $r204", r204 is HttpFetchResult.Success)
            assertEquals(204, (r204 as HttpFetchResult.Success).response.statusCode)
            assertEquals("", r204.response.body)

            val r200 = fetcher.fetchText(server.url("/200"))
            assertTrue(r200 is HttpFetchResult.Success)
            assertEquals(200, (r200 as HttpFetchResult.Success).response.statusCode)
            assertEquals("hello", r200.response.body)

            val r500 = fetcher.fetchText(server.url("/500"))
            assertEquals(HttpFetchResult.Failure(CollectionError.HttpStatus(500)), r500)
        }
    }
}

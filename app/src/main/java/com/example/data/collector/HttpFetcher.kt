package com.example.data.collector

import com.example.domain.collector.CollectionError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class HttpFetchResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val body: String,
    val finalUrl: String
)

sealed interface HttpFetchResult {
    data class Success(val response: HttpFetchResponse) : HttpFetchResult
    data class Failure(val error: CollectionError) : HttpFetchResult
}

interface HttpFetcher {
    suspend fun fetchText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): HttpFetchResult

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 5L * 1024L * 1024L
    }
}

/**
 * OkHttp-backed text fetcher with coroutine cancellation, bounded body size, and zero body/credential logging.
 */
@Singleton
class OkHttpFetcher @Inject constructor(
    private val okHttpClient: OkHttpClient
) : HttpFetcher {

    override suspend fun fetchText(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long
    ): HttpFetchResult = withContext(Dispatchers.IO) {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("Accept", "text/html,text/plain,application/xhtml+xml,*/*;q=0.8")

        headers.forEach { (k, v) -> requestBuilder.header(k, v) }

        val call = okHttpClient.newCall(requestBuilder.build())
        executeCancellable(call, maxBytes)
    }

    private suspend fun executeCancellable(
        call: Call,
        maxBytes: Long
    ): HttpFetchResult = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            call.cancel()
        }

        val result = try {
            executeCallSafely(call, maxBytes) { cont.isCancelled }
        } catch (_: SocketTimeoutException) {
            HttpFetchResult.Failure(CollectionError.NetworkTimeout)
        } catch (_: TooManyRedirectsException) {
            HttpFetchResult.Failure(CollectionError.TooManyRedirects)
        } catch (_: CleartextRedirectBlockedException) {
            HttpFetchResult.Failure(CollectionError.CleartextHttpNotAllowed)
        } catch (e: java.net.UnknownServiceException) {
            val msg = e.message.orEmpty()
            if (msg.contains("CLEARTEXT", ignoreCase = true)) {
                HttpFetchResult.Failure(CollectionError.CleartextHttpNotAllowed)
            } else {
                HttpFetchResult.Failure(CollectionError.NetworkIo(e.javaClass.simpleName))
            }
        } catch (_: InterruptedIOException) {
            if (call.isCanceled()) {
                HttpFetchResult.Failure(CollectionError.Cancelled)
            } else {
                HttpFetchResult.Failure(CollectionError.NetworkTimeout)
            }
        } catch (e: IOException) {
            if (call.isCanceled()) {
                HttpFetchResult.Failure(CollectionError.Cancelled)
            } else {
                HttpFetchResult.Failure(CollectionError.NetworkIo(e.javaClass.simpleName))
            }
        }

        if (cont.isActive) {
            cont.resume(result)
        }
    }

    private fun executeCallSafely(
        call: Call,
        maxBytes: Long,
        isCancelled: () -> Boolean
    ): HttpFetchResult {
        call.execute().use { response ->
            val code = response.code
            if (!response.isSuccessful) {
                return HttpFetchResult.Failure(CollectionError.HttpStatus(code))
            }

            val normalizedHeaders = linkedMapOf<String, String>()
            for (name in response.headers.names()) {
                val value = response.header(name)
                if (value != null) {
                    normalizedHeaders[name.lowercase(Locale.ROOT)] = value
                }
            }

            val body = response.body
            if (body == null) {
                return if (code == 204) {
                    HttpFetchResult.Success(
                        HttpFetchResponse(
                            statusCode = code,
                            headers = normalizedHeaders,
                            body = "",
                            finalUrl = response.request.url.toString()
                        )
                    )
                } else {
                    HttpFetchResult.Failure(CollectionError.EmptyPayload)
                }
            }

            val contentLength = body.contentLength()
            if (contentLength > maxBytes) {
                return HttpFetchResult.Failure(CollectionError.PayloadTooLarge)
            }

            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var totalRead = 0L
            body.byteStream().use { stream ->
                while (true) {
                    if (isCancelled() || call.isCanceled()) {
                        return HttpFetchResult.Failure(CollectionError.Cancelled)
                    }
                    val read = stream.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    if (totalRead > maxBytes) {
                        return HttpFetchResult.Failure(CollectionError.PayloadTooLarge)
                    }
                    out.write(buffer, 0, read)
                }
            }

            val charset = body.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
            val text = String(out.toByteArray(), charset)

            return HttpFetchResult.Success(
                HttpFetchResponse(
                    statusCode = code,
                    headers = normalizedHeaders,
                    body = text,
                    finalUrl = response.request.url.toString()
                )
            )
        }
    }

    companion object {
        const val MAX_REDIRECTS = RedirectLimitInterceptor.DEFAULT_MAX_REDIRECTS
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) ProxyPulse/1.0"
    }
}

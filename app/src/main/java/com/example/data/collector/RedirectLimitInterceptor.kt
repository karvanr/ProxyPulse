package com.example.data.collector

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class TooManyRedirectsException(val maxRedirects: Int) :
    IOException("Exceeded maximum redirect limit of $maxRedirects")

class CleartextRedirectBlockedException :
    IOException("Cleartext HTTP redirect blocked by network security policy")

/**
 * Enforces a strict upper bound on HTTP redirects (default 5) and blocks HTTPS->HTTP
 * cleartext downgrades to non-loopback hosts, ensuring consistent enforcement across all
 * OkHttp downloads when [okhttp3.OkHttpClient.Builder.followRedirects] is disabled.
 */
class RedirectLimitInterceptor(
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var currentRequest = chain.request()
        var response = chain.proceed(currentRequest)
        var redirectCount = 0

        while (isRedirectStatus(response.code)) {
            val location = response.header("Location")
            if (location.isNullOrBlank()) {
                return response
            }

            val nextUrl = currentRequest.url.resolve(location) ?: return response

            if (nextUrl.scheme.equals("http", ignoreCase = true) && !isLoopbackHost(nextUrl.host)) {
                response.close()
                throw CleartextRedirectBlockedException()
            }

            redirectCount++
            if (redirectCount > maxRedirects) {
                response.close()
                throw TooManyRedirectsException(maxRedirects)
            }

            val nextRequest = buildRedirectRequest(currentRequest, nextUrl, response.code)
            response.close()
            currentRequest = nextRequest
            response = chain.proceed(currentRequest)
        }

        return response
    }

    private fun buildRedirectRequest(original: Request, nextUrl: HttpUrl, statusCode: Int): Request {
        val builder = original.newBuilder().url(nextUrl)
        val sameOrigin = original.url.host.equals(nextUrl.host, ignoreCase = true) &&
            original.url.port == nextUrl.port &&
            original.url.scheme.equals(nextUrl.scheme, ignoreCase = true)

        if (!sameOrigin) {
            builder.removeHeader("Authorization")
            builder.removeHeader("Cookie")
        }

        val preserveBody = statusCode == 307 || statusCode == 308
        if (!preserveBody && original.method != "GET" && original.method != "HEAD") {
            builder.method("GET", null)
            builder.removeHeader("Transfer-Encoding")
            builder.removeHeader("Content-Length")
            builder.removeHeader("Content-Type")
        }
        return builder.build()
    }

    companion object {
        const val DEFAULT_MAX_REDIRECTS = 5

        fun isRedirectStatus(code: Int): Boolean =
            code == 300 || code == 301 || code == 302 || code == 303 || code == 307 || code == 308

        fun isLoopbackHost(host: String): Boolean {
            val lower = host.lowercase()
            return lower == "127.0.0.1" || lower == "localhost" || lower == "::1" || lower == "[::1]"
        }
    }
}

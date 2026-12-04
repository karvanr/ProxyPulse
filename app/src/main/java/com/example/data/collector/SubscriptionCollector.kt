package com.example.data.collector

import com.example.data.preferences.UserPreferencesRepository
import com.example.domain.collector.CollectionError
import com.example.domain.collector.SubscriptionUserInfo
import com.example.domain.model.ConfigSource
import com.example.domain.model.SourceType
import com.example.domain.parser.ProxyUriParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Collects configs from subscription URLs (plain text or Base64) and raw URLs (e.g. GitHub raw files).
 * Automatically translates standard GitHub `/blob/` links to `raw.githubusercontent.com` and enforces
 * HTTPS-only fetches matching `network_security_config.xml` (returning a clear typed error for `http://`).
 */
@Singleton
class SubscriptionCollector @Inject constructor(
    private val httpFetcher: HttpFetcher,
    private val userPreferencesRepository: UserPreferencesRepository?
) {
    constructor(httpFetcher: HttpFetcher) : this(httpFetcher, null)

    sealed interface UrlValidationResult {
        data class Valid(val normalizedUrl: String) : UrlValidationResult
        data class Invalid(val error: CollectionError) : UrlValidationResult
    }

    suspend fun collect(
        source: ConfigSource,
        discoveredAtMs: Long = System.currentTimeMillis()
    ): CollectedBatchResult {
        val normalizedUrl = when (val validation = validateAndNormalizeUrl(source.location, source.type)) {
            is UrlValidationResult.Invalid -> return CollectedBatchResult(
                configs = emptyList(),
                totalCandidates = 0,
                duplicateCount = 0,
                failedCount = 0,
                error = validation.error
            )
            is UrlValidationResult.Valid -> validation.normalizedUrl
        }

        val mirrorBase = userPreferencesRepository?.getCurrentSettings()?.githubMirrorBaseUrl?.takeIf { it.isNotBlank() }
        val candidateUrls = buildList {
            add(normalizedUrl)
            // Generate fallback candidates for raw.githubusercontent.com
            val rawMatch = Regex("""^https?://raw\.githubusercontent\.com/([^/]+)/([^/]+)/(?:refs/heads/)?([^/]+)/(.+)$""", RegexOption.IGNORE_CASE).matchEntire(normalizedUrl)
            if (rawMatch != null) {
                val (owner, repo, branch, path) = rawMatch.destructured
                // jsDelivr CDN fallback
                add("https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path")
                if (mirrorBase != null) {
                    add("${mirrorBase.trimEnd('/')}/$normalizedUrl")
                }
            } else if (mirrorBase != null) {
                add("${mirrorBase.trimEnd('/')}/$normalizedUrl")
            }
        }.distinct()

        var lastFailure: HttpFetchResult.Failure? = null
        var successResult: HttpFetchResult.Success? = null

        for (url in candidateUrls) {
            when (val fetchRes = httpFetcher.fetchText(url)) {
                is HttpFetchResult.Success -> {
                    successResult = fetchRes
                    break
                }
                is HttpFetchResult.Failure -> {
                    lastFailure = fetchRes
                }
            }
        }

        return if (successResult != null) {
            val resp = successResult.response
            val userInfo = parseSubscriptionUserInfo(resp.headers["subscription-userinfo"])
            if (resp.body.isBlank()) {
                CollectedBatchResult(
                    configs = emptyList(),
                    totalCandidates = 0,
                    duplicateCount = 0,
                    failedCount = 0,
                    pagesFetched = 1,
                    subscriptionInfo = userInfo,
                    error = CollectionError.EmptyPayload
                )
            } else {
                val combined = ProxyUriParser.parseBatchWithTelegram(
                    rawInput = resp.body,
                    sourceId = source.id.takeIf { it > 0L },
                    sourceName = source.name,
                    discoveredAtMs = discoveredAtMs
                )
                val batch = combined.vpnBatch
                CollectedBatchResult(
                    configs = batch.configs,
                    totalCandidates = batch.totalCandidates,
                    duplicateCount = batch.duplicateCount,
                    failedCount = batch.failedCount,
                    telegramProxies = combined.telegramProxies,
                    pagesFetched = 1,
                    subscriptionInfo = userInfo,
                    error = null
                )
            }
        } else {
            CollectedBatchResult(
                configs = emptyList(),
                totalCandidates = 0,
                duplicateCount = 0,
                failedCount = 0,
                error = lastFailure?.error ?: CollectionError.NetworkIo("All mirror candidates failed")
            )
        }
    }

    companion object {
        private val GITHUB_BLOB_REGEX = Regex(
            """^https?://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.+)$""",
            RegexOption.IGNORE_CASE
        )

        fun validateAndNormalizeUrl(
            rawLocation: String,
            type: SourceType = SourceType.SUBSCRIPTION_URL
        ): UrlValidationResult {
            val trimmed = rawLocation.trim()
            if (trimmed.isEmpty()) return UrlValidationResult.Invalid(CollectionError.InvalidSourceLocation)

            val withScheme = if (!trimmed.contains("://")) {
                "https://$trimmed"
            } else {
                trimmed
            }

            val parsed = withScheme.toHttpUrlOrNull()
                ?: return UrlValidationResult.Invalid(CollectionError.InvalidSourceLocation)

            if (parsed.host.isBlank()) {
                return UrlValidationResult.Invalid(CollectionError.InvalidSourceLocation)
            }

            // network_security_config.xml blocks cleartext HTTP for all non-loopback hosts.
            if (parsed.scheme == "http" && !RedirectLimitInterceptor.isLoopbackHost(parsed.host)) {
                return UrlValidationResult.Invalid(CollectionError.CleartextHttpNotAllowed)
            }

            if (parsed.scheme != "https" && parsed.scheme != "http") {
                return UrlValidationResult.Invalid(CollectionError.InvalidSourceLocation)
            }

            val urlStr = parsed.toString()
            if (type == SourceType.RAW_URL || type == SourceType.SUBSCRIPTION_URL) {
                val blobMatch = GITHUB_BLOB_REGEX.matchEntire(urlStr)
                if (blobMatch != null) {
                    val (owner, repo, branch, path) = blobMatch.destructured
                    return UrlValidationResult.Valid("https://raw.githubusercontent.com/$owner/$repo/$branch/$path")
                }
            }
            return UrlValidationResult.Valid(urlStr)
        }

        fun normalizeUrl(rawLocation: String, type: SourceType = SourceType.SUBSCRIPTION_URL): String? {
            return when (val result = validateAndNormalizeUrl(rawLocation, type)) {
                is UrlValidationResult.Valid -> result.normalizedUrl
                is UrlValidationResult.Invalid -> null
            }
        }

        fun parseSubscriptionUserInfo(headerValue: String?): SubscriptionUserInfo? {
            if (headerValue.isNullOrBlank()) return null
            val parts = headerValue.split(';')
            var upload: Long? = null
            var download: Long? = null
            var total: Long? = null
            var expire: Long? = null

            for (part in parts) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim().lowercase(Locale.ROOT)
                val valNum = part.substring(eq + 1).trim().toLongOrNull() ?: continue
                when (key) {
                    "upload" -> upload = valNum
                    "download" -> download = valNum
                    "total" -> total = valNum
                    "expire" -> expire = valNum
                }
            }

            return if (upload != null || download != null || total != null || expire != null) {
                SubscriptionUserInfo(upload, download, total, expire)
            } else {
                null
            }
        }
    }
}

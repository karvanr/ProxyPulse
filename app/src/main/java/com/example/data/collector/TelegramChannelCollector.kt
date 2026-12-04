package com.example.data.collector

import com.example.data.preferences.UserPreferencesRepository
import com.example.domain.collector.CollectionError
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TelegramProxy
import com.example.domain.parser.ProxyUriParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

data class CollectedBatchResult(
    val configs: List<ProxyConfig>,
    val totalCandidates: Int,
    val duplicateCount: Int,
    val failedCount: Int,
    val telegramProxies: List<TelegramProxy> = emptyList(),
    val messagesScanned: Int = 0,
    val pagesFetched: Int = 0,
    val subscriptionInfo: com.example.domain.collector.SubscriptionUserInfo? = null,
    val error: CollectionError? = null
)

/**
 * Collects proxy configs from a public Telegram channel (`https://t.me/s/<channel>` or user-configured mirror),
 * paginating backward with `?before=<id>` up to [ConfigSource.telegramMaxPages]
 * and [ConfigSource.telegramRecentLimit].
 */
@Singleton
class TelegramChannelCollector(
    private val httpFetcher: HttpFetcher,
    private val mirrorBaseUrlProvider: suspend () -> String
) {
    @Inject
    constructor(
        httpFetcher: HttpFetcher,
        userPreferencesRepository: UserPreferencesRepository
    ) : this(
        httpFetcher = httpFetcher,
        mirrorBaseUrlProvider = { userPreferencesRepository.getTelegramMirrorBaseUrl() }
    )

    constructor(httpFetcher: HttpFetcher) : this(
        httpFetcher = httpFetcher,
        mirrorBaseUrlProvider = { TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL }
    )

    suspend fun collect(
        source: ConfigSource,
        discoveredAtMs: Long = System.currentTimeMillis()
    ): CollectedBatchResult {
        val mirrorBaseUrl = mirrorBaseUrlProvider()
        val target = TelegramHtmlParser.normalizeChannel(source.location, mirrorBaseUrl)
            ?: return CollectedBatchResult(
                configs = emptyList(),
                totalCandidates = 0,
                duplicateCount = 0,
                failedCount = 0,
                error = CollectionError.InvalidSourceLocation
            )

        val maxPages = source.telegramMaxPages.coerceIn(1, MAX_ALLOWED_PAGES)
        val recentLimit = source.telegramRecentLimit.coerceIn(1, MAX_ALLOWED_MESSAGES)

        val collectedMessages = ArrayList<TelegramMessageChunk>()
        val seenPostIds = HashSet<Long>()
        var currentBeforeId: Long? = null
        var pagesFetched = 0

        for (pageIndex in 0 until maxPages) {
            currentCoroutineContext().ensureActive()
            val url = target.pageUrl(currentBeforeId, mirrorBaseUrl)
            when (val fetchResult = httpFetcher.fetchText(url)) {
                is HttpFetchResult.Failure -> {
                    // If later pagination pages fail after collecting page 1+, preserve what we already scanned.
                    if (pagesFetched == 0) {
                        return CollectedBatchResult(
                            configs = emptyList(),
                            totalCandidates = 0,
                            duplicateCount = 0,
                            failedCount = 0,
                            messagesScanned = 0,
                            pagesFetched = 0,
                            error = fetchResult.error
                        )
                    } else {
                        break
                    }
                }

                is HttpFetchResult.Success -> {
                    pagesFetched++
                    val parsedPage = TelegramHtmlParser.parsePage(fetchResult.response.body)
                    if (parsedPage.messages.isEmpty()) break

                    var addedFromPage = 0
                    for (chunk in parsedPage.messages) {
                        val id = chunk.postId
                        if (id == null || seenPostIds.add(id)) {
                            collectedMessages.add(chunk)
                            addedFromPage++
                            if (collectedMessages.size >= recentLimit) break
                        }
                    }

                    if (collectedMessages.size >= recentLimit || addedFromPage == 0) {
                        break
                    }

                    val nextBefore = parsedPage.nextBeforeId
                    if (nextBefore == null || nextBefore <= 0L) break
                    if (currentBeforeId != null && nextBefore >= currentBeforeId) break
                    currentBeforeId = nextBefore
                }
            }
        }

        if (collectedMessages.isEmpty()) {
            return CollectedBatchResult(
                configs = emptyList(),
                totalCandidates = 0,
                duplicateCount = 0,
                failedCount = 0,
                messagesScanned = 0,
                pagesFetched = pagesFetched,
                error = null
            )
        }

        val combinedPayload = collectedMessages
            .asSequence()
            .take(recentLimit)
            .map { it.extractedText }
            .filter { it.isNotBlank() }
            .joinToString("\n")

        val combined = ProxyUriParser.parseBatchWithTelegram(
            rawInput = combinedPayload,
            sourceId = source.id.takeIf { it > 0L },
            sourceName = source.name,
            discoveredAtMs = discoveredAtMs
        )
        val batch = combined.vpnBatch

        return CollectedBatchResult(
            configs = batch.configs,
            totalCandidates = batch.totalCandidates,
            duplicateCount = batch.duplicateCount,
            failedCount = batch.failedCount,
            telegramProxies = combined.telegramProxies,
            messagesScanned = collectedMessages.size.coerceAtMost(recentLimit),
            pagesFetched = pagesFetched,
            error = null
        )
    }

    companion object {
        const val MAX_ALLOWED_PAGES = 20
        const val MAX_ALLOWED_MESSAGES = 1000
    }
}

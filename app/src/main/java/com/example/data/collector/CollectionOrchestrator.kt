package com.example.data.collector

import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.data.repository.TelegramProxyRepository
import com.example.domain.collector.BatchCollectionReport
import com.example.domain.collector.CollectionError
import com.example.domain.collector.CollectionProgress
import com.example.domain.collector.IpCountryResolver
import com.example.domain.collector.SourceCollectionReport
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.SourceType
import com.example.domain.parser.CountryFlagDetector
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates collection across enabled sources with bounded concurrency, global Room deduplication,
 * separate Telegram MTProto persistence, source statistics updates, and live progress reporting.
 */
@Singleton
class CollectionOrchestrator @Inject constructor(
    private val sourceRepository: SourceRepository,
    private val proxyRepository: ProxyRepository,
    private val telegramCollector: TelegramChannelCollector,
    private val subscriptionCollector: SubscriptionCollector,
    private val ipCountryResolver: IpCountryResolver,
    private val telegramProxyRepository: TelegramProxyRepository? = null,
    private val userPreferencesRepository: UserPreferencesRepository? = null
) {
    suspend fun collectSource(sourceId: Long): SourceCollectionReport? {
        val source = sourceRepository.getById(sourceId) ?: return null
        return collectSingleSource(source)
    }

    fun collectAllEnabledFlow(concurrencyLimit: Int = DEFAULT_CONCURRENCY): Flow<CollectionProgress> = channelFlow {
        val startMs = System.currentTimeMillis()
        val settings = userPreferencesRepository?.getCurrentSettings() ?: com.example.data.preferences.UserSettings()
        val enabledSources = sourceRepository.getEffectiveEnabledSources(settings)
        if (enabledSources.isEmpty()) {
            send(CollectionProgress.Completed(BatchCollectionReport(emptyList(), durationMs = 0L)))
            return@channelFlow
        }

        val total = enabledSources.size
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(concurrencyLimit.coerceIn(1, MAX_CONCURRENCY))
        val reports = java.util.Collections.synchronizedList(ArrayList<SourceCollectionReport>(total))

        send(
            CollectionProgress.Running(
                completedSources = 0,
                totalSources = total,
                currentSourceName = enabledSources.first().name,
                partialReports = emptyList()
            )
        )

        coroutineScope {
            enabledSources.map { source ->
                async {
                    semaphore.withPermit {
                        val report = collectSingleSource(source)
                        reports.add(report)
                        val doneCount = completed.incrementAndGet()
                        send(
                            CollectionProgress.Running(
                                completedSources = doneCount,
                                totalSources = total,
                                currentSourceName = source.name,
                                partialReports = reports.toList()
                            )
                        )
                        report
                    }
                }
            }.awaitAll()
        }

        val totalDuration = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        send(CollectionProgress.Completed(BatchCollectionReport(reports.toList(), totalDuration)))
    }

    fun collectRepositoryFlow(repoId: com.example.data.repository.BuiltInRepoId, concurrencyLimit: Int = DEFAULT_CONCURRENCY): Flow<CollectionProgress> = channelFlow {
        val startMs = System.currentTimeMillis()
        val repoSources = sourceRepository.getEnabledSourcesForRepository(repoId)
        if (repoSources.isEmpty()) {
            send(CollectionProgress.Completed(BatchCollectionReport(emptyList(), durationMs = 0L)))
            return@channelFlow
        }

        val total = repoSources.size
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(concurrencyLimit.coerceIn(1, MAX_CONCURRENCY))
        val reports = java.util.Collections.synchronizedList(ArrayList<SourceCollectionReport>(total))

        send(
            CollectionProgress.Running(
                completedSources = 0,
                totalSources = total,
                currentSourceName = repoSources.first().name,
                partialReports = emptyList()
            )
        )

        coroutineScope {
            repoSources.map { source ->
                async {
                    semaphore.withPermit {
                        val report = collectSingleSource(source)
                        reports.add(report)
                        val doneCount = completed.incrementAndGet()
                        send(
                            CollectionProgress.Running(
                                completedSources = doneCount,
                                totalSources = total,
                                currentSourceName = source.name,
                                partialReports = reports.toList()
                            )
                        )
                        report
                    }
                }
            }.awaitAll()
        }

        val totalDuration = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        send(CollectionProgress.Completed(BatchCollectionReport(reports.toList(), totalDuration)))
    }

    suspend fun collectSingleSource(source: ConfigSource): SourceCollectionReport {
        val startedAtMs = System.currentTimeMillis()
        val rawResult = when (source.type) {
            SourceType.TELEGRAM_CHANNEL -> telegramCollector.collect(source, startedAtMs)
            SourceType.SUBSCRIPTION_URL, SourceType.RAW_URL, SourceType.CUSTOM_BACKEND ->
                subscriptionCollector.collect(source, startedAtMs)
            SourceType.MANUAL_CLIPBOARD, SourceType.MANUAL_QR, SourceType.MANUAL_FILE ->
                CollectedBatchResult(
                    configs = emptyList(),
                    totalCandidates = 0,
                    duplicateCount = 0,
                    failedCount = 0,
                    error = CollectionError.InvalidSourceLocation
                )
        }

        val enrichedConfigs = enrichMissingCountries(rawResult.configs)
        val insertResult = if (enrichedConfigs.isNotEmpty()) {
            proxyRepository.insertConfigsDeduplicatedWithIds(enrichedConfigs)
        } else {
            ProxyRepository.InsertBatchResult(0, emptyList())
        }
        val newlyAdded = insertResult.insertedCount

        val telegramAdded = if (rawResult.telegramProxies.isNotEmpty() && telegramProxyRepository != null) {
            telegramProxyRepository.insertDeduplicated(rawResult.telegramProxies)
        } else {
            0
        }

        val dbDuplicates = (enrichedConfigs.size - newlyAdded).coerceAtLeast(0)
        val totalDuplicates = rawResult.duplicateCount + dbDuplicates
        val finishedAtMs = System.currentTimeMillis()

        val foundCountTotal = enrichedConfigs.size + rawResult.telegramProxies.size
        sourceRepository.recordCollectionStats(
            sourceId = source.id,
            updatedAtMs = finishedAtMs,
            foundCount = if (rawResult.error == null) foundCountTotal else source.lastFoundCount,
            errorCode = rawResult.error?.toLogCode()
        )

        return SourceCollectionReport(
            sourceId = source.id,
            sourceName = source.name,
            sourceType = source.type,
            totalCandidates = rawResult.totalCandidates + rawResult.telegramProxies.size,
            parsedUniqueCount = enrichedConfigs.size,
            newlyAddedCount = newlyAdded,
            duplicateCount = totalDuplicates,
            failedCount = rawResult.failedCount,
            newlyAddedConfigIds = insertResult.insertedIds,
            telegramProxiesAddedCount = telegramAdded,
            messagesScanned = rawResult.messagesScanned,
            pagesFetched = rawResult.pagesFetched,
            subscriptionInfo = rawResult.subscriptionInfo,
            durationMs = (finishedAtMs - startedAtMs).coerceAtLeast(0L),
            error = rawResult.error
        )
    }

    private suspend fun enrichMissingCountries(configs: List<ProxyConfig>): List<ProxyConfig> {
        return configs.map { cfg ->
            if (!cfg.countryCode.isNullOrBlank()) {
                if (cfg.hostCountryCode == null) {
                    cfg.copy(hostCountryCode = cfg.countryCode, hostCountryFlag = cfg.countryFlag)
                } else {
                    cfg
                }
            } else if (ipCountryResolver === com.example.domain.collector.NoOpIpCountryResolver) {
                cfg
            } else {
                val resolved = ipCountryResolver.resolveCountryCode(cfg.server)
                val flag = CountryFlagDetector.flagForCountryCode(resolved)
                if (resolved != null && flag != null) {
                    cfg.copy(
                        countryCode = resolved,
                        countryFlag = flag,
                        hostCountryCode = resolved,
                        hostCountryFlag = flag
                    )
                } else {
                    cfg
                }
            }
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 3
        const val MAX_CONCURRENCY = 6
    }
}

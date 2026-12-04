package com.example.domain.collector

import com.example.domain.model.ProxyConfig
import com.example.domain.model.SourceType

/**
 * Typed collection error so UI layers (localized in Phase 5) can render user-friendly
 * messages without exposing raw credentials or URLs with embedded secrets.
 */
sealed class CollectionError {
    data object InvalidSourceLocation : CollectionError()
    data object CleartextHttpNotAllowed : CollectionError()
    data object TooManyRedirects : CollectionError()
    data class HttpStatus(val code: Int) : CollectionError()
    data object NetworkTimeout : CollectionError()
    data class NetworkIo(val summary: String) : CollectionError()
    data object PayloadTooLarge : CollectionError()
    data object EmptyPayload : CollectionError()
    data object FileReadFailed : CollectionError()
    data object Cancelled : CollectionError()

    fun toLogCode(): String = when (this) {
        InvalidSourceLocation -> "invalid_location"
        CleartextHttpNotAllowed -> "cleartext_http_blocked"
        TooManyRedirects -> "too_many_redirects"
        is HttpStatus -> "http_$code"
        NetworkTimeout -> "timeout"
        is NetworkIo -> "io_error:$summary"
        PayloadTooLarge -> "payload_too_large"
        EmptyPayload -> "empty_payload"
        FileReadFailed -> "file_read_failed"
        Cancelled -> "cancelled"
    }
}

data class SubscriptionUserInfo(
    val uploadBytes: Long? = null,
    val downloadBytes: Long? = null,
    val totalBytes: Long? = null,
    val expireEpochSeconds: Long? = null
)

data class SourceCollectionReport(
    val sourceId: Long,
    val sourceName: String,
    val sourceType: SourceType,
    val totalCandidates: Int,
    val parsedUniqueCount: Int,
    val newlyAddedCount: Int,
    val duplicateCount: Int,
    val failedCount: Int,
    val newlyAddedConfigIds: List<Long> = emptyList(),
    val telegramProxiesAddedCount: Int = 0,
    val messagesScanned: Int = 0,
    val pagesFetched: Int = 0,
    val subscriptionInfo: SubscriptionUserInfo? = null,
    val durationMs: Long = 0L,
    val error: CollectionError? = null
) {
    val isSuccess: Boolean get() = error == null
}

data class BatchCollectionReport(
    val reports: List<SourceCollectionReport>,
    val durationMs: Long
) {
    val totalNewlyAdded: Int get() = reports.sumOf { it.newlyAddedCount }
    val totalNewlyAddedIds: List<Long> get() = reports.flatMap { it.newlyAddedConfigIds }.distinct()
    val totalTelegramProxiesAdded: Int get() = reports.sumOf { it.telegramProxiesAddedCount }
    val totalDuplicates: Int get() = reports.sumOf { it.duplicateCount }
    val totalFailedCandidates: Int get() = reports.sumOf { it.failedCount }
    val succeededSources: Int get() = reports.count { it.isSuccess }
    val failedSources: Int get() = reports.count { !it.isSuccess }
}

sealed interface CollectionProgress {
    data object Idle : CollectionProgress
    data class Running(
        val completedSources: Int,
        val totalSources: Int,
        val currentSourceName: String,
        val partialReports: List<SourceCollectionReport>
    ) : CollectionProgress

    data class Completed(val report: BatchCollectionReport) : CollectionProgress
}

data class ManualImportOutcome(
    val configs: List<ProxyConfig>,
    val totalCandidates: Int,
    val newlyAddedCount: Int,
    val duplicateCount: Int,
    val failedCount: Int,
    val detectedSubscriptionUrl: String? = null,
    val error: CollectionError? = null
)

/**
 * Optional IP-to-country lookup hook. Disabled / no-op by default to avoid sending proxy
 * endpoints to external GeoIP APIs unless an offline database or user-approved resolver is plugged in.
 */
interface IpCountryResolver {
    suspend fun resolveCountryCode(serverHostOrIp: String): String?
}

object NoOpIpCountryResolver : IpCountryResolver {
    override suspend fun resolveCountryCode(serverHostOrIp: String): String? = null
}

package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.SourceType
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestStage
import com.example.domain.model.VerificationStatus

@Entity(
    tableName = "proxy_configs",
    indices = [
        Index(value = ["normalizedHash"], unique = true),
        Index(value = ["healthScore"]),
        Index(value = ["sourceId"])
    ]
)
data class ProxyConfigEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val normalizedHash: String,
    val protocol: ProxyProtocol,
    val server: String,
    val port: Int,
    val credential: String,
    val method: String? = null,
    val transport: String,
    val security: SecurityType,
    val sni: String? = null,
    val host: String? = null,
    val path: String? = null,
    val serviceName: String? = null,
    val fingerprint: String? = null,
    val publicKey: String? = null,
    val shortId: String? = null,
    val spiderX: String? = null,
    val flow: String? = null,
    val alpn: List<String> = emptyList(),
    val allowInsecure: Boolean = false,
    val encryption: String? = null,
    val headerType: String? = null,
    val alterId: Int = 0,
    val obfs: String? = null,
    val obfsPassword: String? = null,
    val upMbps: Int? = null,
    val downMbps: Int? = null,
    val congestionControl: String? = null,
    val udpRelayMode: String? = null,
    val remark: String,
    val countryCode: String? = null,
    val countryFlag: String? = null,
    val sourceId: Long? = null,
    val sourceName: String = "",
    val rawUri: String,
    val discoveredAtMs: Long,
    val lastTestedAtMs: Long? = null,
    val lastLatencyMs: Int? = null,
    val lastDownloadSpeedMbps: Double? = null,
    val lastUploadSpeedMbps: Double? = null,
    val packetLossPercent: Double? = null,
    val verificationStatus: VerificationStatus = VerificationStatus.UNTESTED,
    val hostCountryCode: String? = null,
    val hostCountryFlag: String? = null,
    val exitCountryCode: String? = null,
    val exitCountryFlag: String? = null,
    val consecutiveFailures: Int = 0,
    val lastCountedFailureAtMs: Long? = null,
    val healthScore: Int = 0,
    val isFavorite: Boolean = false,
    val isEnabled: Boolean = true,
    val riskLevel: ConfigRiskLevel = ConfigRiskLevel.PUBLIC_TLS_WARNING,
    val extraParams: Map<String, String> = emptyMap()
)

@Entity(
    tableName = "config_sources",
    indices = [Index(value = ["location"], unique = true)]
)
data class ConfigSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val type: SourceType,
    val location: String,
    val isEnabled: Boolean = true,
    val isBuiltIn: Boolean = false,
    val builtInGroup: String? = null,
    val telegramMaxPages: Int = 3,
    val telegramRecentLimit: Int = 60,
    val lastUpdatedAtMs: Long? = null,
    val lastFoundCount: Int = 0,
    val lastError: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "test_results",
    foreignKeys = [
        ForeignKey(
            entity = ProxyConfigEntity::class,
            parentColumns = ["id"],
            childColumns = ["configId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["configId", "testedAtMs"])]
)
data class TestResultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val configId: Long,
    val testedAtMs: Long,
    val stage: TestStage,
    val success: Boolean,
    val latencyMs: Int? = null,
    val downloadSpeedMbps: Double? = null,
    val uploadSpeedMbps: Double? = null,
    val packetLossPercent: Double? = null,
    val errorCode: String? = null,
    val outcome: TestOutcomeStatus = if (success) TestOutcomeStatus.SUCCESS else TestOutcomeStatus.CONFIG_DEAD,
    val baselinePassed: Boolean = true
)

@Entity(
    tableName = "removed_config_tombstones",
    indices = [Index(value = ["removedAtMs"])]
)
data class RemovedConfigTombstoneEntity(
    @PrimaryKey val normalizedHash: String,
    val removedAtMs: Long
)

@Entity(
    tableName = "telegram_proxies",
    indices = [
        Index(value = ["normalizedHash"], unique = true),
        Index(value = ["sourceId"])
    ]
)
data class TelegramProxyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val normalizedHash: String,
    val server: String,
    val port: Int,
    val secret: String,
    val remark: String = "",
    val sourceId: Long? = null,
    val sourceName: String = "",
    val discoveredAtMs: Long,
    val lastCheckedAtMs: Long? = null,
    val lastLatencyMs: Int? = null,
    val isReachable: Boolean? = null,
    val rawUri: String
)

@Entity(
    tableName = "ip_geolocation_cache",
    indices = [Index(value = ["resolvedAtMs"])]
)
data class IpGeolocationCacheEntity(
    @PrimaryKey val ip: String,
    val countryCode: String,
    val resolvedAtMs: Long
)

package com.example.domain.model

import kotlinx.serialization.Serializable

/**
 * Normalized, protocol-agnostic representation of a proxy/VPN endpoint.
 */
@Serializable
data class ProxyConfig(
    val id: Long = 0L,
    val normalizedHash: String,
    val protocol: ProxyProtocol,
    val server: String,
    val port: Int,
    /** UUID (vmess/vless/tuic) or password (trojan/ss/hysteria2). */
    val credential: String,
    /** Cipher/method for Shadowsocks or security cipher for VMess (e.g., auto, aes-128-gcm). */
    val method: String? = null,
    val transport: TransportType = TransportType.TCP,
    val security: SecurityType = SecurityType.NONE,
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
    /** User-visible remark/label (UTF-8 percent-decoded). */
    val remark: String,
    /** ISO 3166-1 alpha-2 country code (e.g., "DE", "US") if detected. */
    val countryCode: String? = null,
    /** Flag emoji (e.g., "🇩🇪") if detected or derived from countryCode. */
    val countryFlag: String? = null,
    val sourceId: Long? = null,
    val sourceName: String = "",
    val rawUri: String,
    val discoveredAtMs: Long = System.currentTimeMillis(),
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
    /** Health score in [0, 100], computed from success rate, median latency, jitter, recency. */
    val healthScore: Int = 0,
    val isFavorite: Boolean = false,
    val isEnabled: Boolean = true,
    val riskLevel: ConfigRiskLevel = ConfigRiskLevel.PUBLIC_TLS_WARNING,
    val extraParams: Map<String, String> = emptyMap()
)

@Serializable
data class ConfigSource(
    val id: Long = 0L,
    val name: String,
    val type: SourceType,
    /** Channel username/URL (e.g., "v2ray_configs" or "https://t.me/s/...") or subscription URL. */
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

@Serializable
data class TestResult(
    val id: Long = 0L,
    val configId: Long,
    val testedAtMs: Long = System.currentTimeMillis(),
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

/**
 * Separate domain entity for Telegram MTProto proxies (`tg://proxy?...` / `https://t.me/proxy?...`).
 * MTProto proxies are NOT tunnelable VPN configs for sing-box and must remain strictly isolated
 * from VPN server lists and auto-connect pipelines.
 */
@Serializable
data class TelegramProxy(
    val id: Long = 0L,
    val normalizedHash: String,
    val server: String,
    val port: Int,
    val secret: String,
    val remark: String = "",
    val sourceId: Long? = null,
    val sourceName: String = "",
    val discoveredAtMs: Long = System.currentTimeMillis(),
    val lastCheckedAtMs: Long? = null,
    val lastLatencyMs: Int? = null,
    val isReachable: Boolean? = null,
    val rawUri: String
) {
    val telegramDeepLink: String
        get() = "tg://proxy?server=$server&port=$port&secret=$secret"
}

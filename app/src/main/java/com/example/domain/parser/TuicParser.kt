package com.example.domain.parser

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `tuic://uuid:password@host:port?...#remark` URIs.
 */
object TuicParser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        if (split.scheme != "tuic") return null
        val auth = UriParseHelpers.parseAuthority(split.authority, requireUserInfo = true) ?: return null

        val colonIdx = auth.userInfo.indexOf(':')
        val uuid: String
        val password: String
        if (colonIdx > 0) {
            uuid = auth.userInfo.substring(0, colonIdx)
            password = auth.userInfo.substring(colonIdx + 1)
        } else {
            uuid = auth.userInfo
            password = ""
        }
        if (uuid.isEmpty()) return null

        val q = split.queryParams
        val allowInsecure = UriParseHelpers.parseTruthyBoolean(q["allow_insecure"]) ||
            UriParseHelpers.parseTruthyBoolean(q["allowInsecure"]) ||
            UriParseHelpers.parseTruthyBoolean(q["insecure"])

        val knownKeys = setOf(
            "sni", "alpn", "congestion_control", "udp_relay_mode",
            "allow_insecure", "allowInsecure", "insecure", "disable_sni"
        )
        val extra = q.filterKeys { it !in knownKeys }.toMutableMap()
        if (password.isNotEmpty()) extra["tuic_password"] = password
        q["disable_sni"]?.let { extra["disable_sni"] = it }

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.TUIC,
            server = auth.host,
            port = auth.port,
            credential = uuid,
            transport = TransportType.QUIC,
            security = SecurityType.TLS,
            sni = q["sni"]?.takeIf { it.isNotBlank() },
            alpn = UriParseHelpers.parseAlpn(q["alpn"]),
            allowInsecure = allowInsecure,
            congestionControl = q["congestion_control"]?.takeIf { it.isNotBlank() },
            udpRelayMode = q["udp_relay_mode"]?.takeIf { it.isNotBlank() },
            remark = split.remark,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

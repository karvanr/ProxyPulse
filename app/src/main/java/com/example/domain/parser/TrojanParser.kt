package com.example.domain.parser

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `trojan://` URIs. Trojan defaults to TLS unless `security=none` or `security=reality` is explicitly set.
 */
object TrojanParser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        if (split.scheme != "trojan") return null
        val auth = UriParseHelpers.parseAuthority(split.authority, requireUserInfo = true) ?: return null

        val q = split.queryParams
        val transport = TransportType.fromWire(q["type"])
        val security = if (q["security"].isNullOrBlank()) {
            SecurityType.TLS
        } else {
            SecurityType.fromWire(q["security"])
        }
        val allowInsecure = UriParseHelpers.parseTruthyBoolean(q["allowInsecure"]) ||
            UriParseHelpers.parseTruthyBoolean(q["insecure"])

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.TROJAN,
            server = auth.host,
            port = auth.port,
            credential = auth.userInfo,
            transport = transport,
            security = security,
            sni = q["sni"]?.takeIf { it.isNotBlank() } ?: q["peer"]?.takeIf { it.isNotBlank() },
            host = q["host"]?.takeIf { it.isNotBlank() },
            path = q["path"]?.takeIf { it.isNotBlank() },
            serviceName = q["serviceName"]?.takeIf { it.isNotBlank() },
            fingerprint = q["fp"]?.takeIf { it.isNotBlank() },
            publicKey = q["pbk"]?.takeIf { it.isNotBlank() },
            shortId = q["sid"]?.takeIf { it.isNotBlank() },
            flow = q["flow"]?.takeIf { it.isNotBlank() },
            alpn = UriParseHelpers.parseAlpn(q["alpn"]),
            allowInsecure = allowInsecure,
            headerType = q["headerType"]?.takeIf { it.isNotBlank() },
            remark = split.remark,
            rawUri = trimmed
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

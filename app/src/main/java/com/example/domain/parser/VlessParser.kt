package com.example.domain.parser

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `vless://` URIs including Reality (`pbk`, `sid`, `spx`, `flow`), TLS, WS, gRPC, HTTPUpgrade, and XHTTP.
 */
object VlessParser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        if (split.scheme != "vless") return null
        val auth = UriParseHelpers.parseAuthority(split.authority, requireUserInfo = true) ?: return null

        val q = split.queryParams
        val transport = TransportType.fromWire(q["type"])
        val security = SecurityType.fromWire(q["security"])
        val allowInsecure = UriParseHelpers.parseTruthyBoolean(q["allowInsecure"]) ||
            UriParseHelpers.parseTruthyBoolean(q["insecure"])

        val knownKeys = setOf(
            "type", "security", "sni", "host", "path", "serviceName", "fp", "pbk", "sid",
            "spx", "flow", "alpn", "allowInsecure", "insecure", "encryption", "headerType", "mode"
        )
        val extra = q.filterKeys { it !in knownKeys }

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.VLESS,
            server = auth.host,
            port = auth.port,
            credential = auth.userInfo,
            transport = transport,
            security = security,
            sni = q["sni"]?.takeIf { it.isNotBlank() },
            host = q["host"]?.takeIf { it.isNotBlank() },
            path = q["path"]?.takeIf { it.isNotBlank() },
            serviceName = q["serviceName"]?.takeIf { it.isNotBlank() },
            fingerprint = q["fp"]?.takeIf { it.isNotBlank() },
            publicKey = q["pbk"]?.takeIf { it.isNotBlank() },
            shortId = q["sid"]?.takeIf { it.isNotBlank() },
            spiderX = q["spx"]?.takeIf { it.isNotBlank() },
            flow = q["flow"]?.takeIf { it.isNotBlank() },
            alpn = UriParseHelpers.parseAlpn(q["alpn"]),
            allowInsecure = allowInsecure,
            encryption = q["encryption"]?.takeIf { it.isNotBlank() } ?: "none",
            headerType = q["headerType"]?.takeIf { it.isNotBlank() } ?: q["mode"]?.takeIf { it.isNotBlank() },
            remark = split.remark,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

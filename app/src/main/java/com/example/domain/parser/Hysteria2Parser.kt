package com.example.domain.parser

import com.example.core.i18n.SearchNormalizer
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `hysteria2://` and `hy2://` URIs including `obfs`, `obfs-password`, `sni`, `insecure`, and `alpn`.
 */
object Hysteria2Parser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        if (split.scheme != "hysteria2" && split.scheme != "hy2") return null

        val atIdx = split.authority.lastIndexOf('@')
        if (atIdx <= 0) return null
        val userInfo = SearchNormalizer.percentDecodeUtf8(
            split.authority.substring(0, atIdx),
            plusAsSpace = false
        )
        if (userInfo.isEmpty()) return null

        val hostPortSpec = split.authority.substring(atIdx + 1)
        val (host, firstPort, multiPortSpec) = parseHostAndPortSpec(hostPortSpec) ?: return null

        val q = split.queryParams
        val allowInsecure = UriParseHelpers.parseTruthyBoolean(q["insecure"]) ||
            UriParseHelpers.parseTruthyBoolean(q["allowInsecure"])

        val knownKeys = setOf(
            "sni", "insecure", "allowInsecure", "obfs", "obfs-password",
            "alpn", "upmbps", "downmbps", "pinSHA256", "mport"
        )
        val extra = q.filterKeys { it !in knownKeys }.toMutableMap()
        val effectiveMport = multiPortSpec ?: q["mport"]?.takeIf { it.isNotBlank() }
        if (effectiveMport != null) {
            extra["mport"] = effectiveMport
        }

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.HYSTERIA2,
            server = host,
            port = firstPort,
            credential = userInfo,
            transport = TransportType.QUIC,
            security = SecurityType.TLS,
            sni = q["sni"]?.takeIf { it.isNotBlank() },
            alpn = UriParseHelpers.parseAlpn(q["alpn"]),
            allowInsecure = allowInsecure,
            obfs = q["obfs"]?.takeIf { it.isNotBlank() },
            obfsPassword = q["obfs-password"]?.takeIf { it.isNotBlank() },
            upMbps = q["upmbps"]?.toIntOrNull(),
            downMbps = q["downmbps"]?.toIntOrNull(),
            remark = split.remark,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }

    private fun parseHostAndPortSpec(hostPortSpec: String): Triple<String, Int, String?>? {
        val trimmed = hostPortSpec.trim()
        if (trimmed.isEmpty()) return null

        val host: String
        val portSpec: String
        if (trimmed.startsWith("[")) {
            val closeBracket = trimmed.indexOf(']')
            if (closeBracket <= 1) return null
            host = trimmed.substring(1, closeBracket).trim()
            val afterBracket = trimmed.substring(closeBracket + 1)
            if (!afterBracket.startsWith(":")) return null
            portSpec = afterBracket.substring(1).trim()
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx <= 0) return null
            host = trimmed.substring(0, colonIdx).trim()
            portSpec = trimmed.substring(colonIdx + 1).trim()
        }

        if (host.isEmpty() || host.contains(Regex("\\s")) || portSpec.isEmpty()) return null

        val segments = portSpec.split(',')
        var firstPort: Int? = null
        var isMultiOrRange = segments.size > 1
        for (segmentRaw in segments) {
            val segment = segmentRaw.trim()
            if (segment.isEmpty()) return null
            if (segment.contains('-')) {
                isMultiOrRange = true
                val bounds = segment.split('-')
                if (bounds.size != 2) return null
                val start = bounds[0].trim().toIntOrNull() ?: return null
                val end = bounds[1].trim().toIntOrNull() ?: return null
                if (start !in 1..65535 || end !in 1..65535 || start > end) return null
                if (firstPort == null) firstPort = start
            } else {
                val p = segment.toIntOrNull() ?: return null
                if (p !in 1..65535) return null
                if (firstPort == null) firstPort = p
            }
        }

        val resolvedFirst = firstPort ?: return null
        return Triple(host, resolvedFirst, if (isMultiOrRange) portSpec else null)
    }
}

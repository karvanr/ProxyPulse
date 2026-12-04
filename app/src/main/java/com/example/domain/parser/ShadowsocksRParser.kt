package com.example.domain.parser

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `ssr://<base64(host:port:protocol:method:obfs:base64(password)/?obfsparam=...&protoparam=...&remarks=...&group=...)>`
 * URIs cleanly so subscription feeds containing ShadowsocksR links (e.g. ssr.txt) parse accurately.
 * Note: sing-box v1.11.4 dropped shadowsocksr outbound support, so parsed SSR entries are flagged as
 * engine-incompatible at validation/connection time rather than failing ingestion silently.
 */
object ShadowsocksRParser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("ssr://", ignoreCase = true)) return null
        val payload = trimmed.substring(6).substringBefore('#').trim()
        if (payload.isEmpty()) return null

        val decoded = UriParseHelpers.decodeBase64Flexible(payload) ?: return null
        val slashIdx = decoded.indexOf("/?")
        val mainPart = if (slashIdx >= 0) decoded.substring(0, slashIdx) else decoded
        val queryPart = if (slashIdx >= 0) decoded.substring(slashIdx + 2) else ""

        // host:port:protocol:method:obfs:base64pass (host may be IPv6 containing ':')
        val segments = mainPart.split(':')
        if (segments.size < 6) return null

        val encodedPass = segments.last()
        val obfs = segments[segments.size - 2].trim()
        val method = segments[segments.size - 3].trim()
        val ssrProto = segments[segments.size - 4].trim()
        val portStr = segments[segments.size - 5].trim()
        val hostRaw = segments.subList(0, segments.size - 5).joinToString(":").trim()
            .removePrefix("[").removeSuffix("]")

        val port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (hostRaw.isEmpty() || method.isEmpty()) return null
        val password = UriParseHelpers.decodeBase64Flexible(encodedPass).orEmpty()

        val queryParams = UriParseHelpers.parseQueryParams(queryPart)
        val remarkDecoded = queryParams["remarks"]?.let { UriParseHelpers.decodeBase64Flexible(it) }
            ?: trimmed.substringAfter('#', "")
        val groupDecoded = queryParams["group"]?.let { UriParseHelpers.decodeBase64Flexible(it) }

        val extra = buildMap {
            if (ssrProto.isNotEmpty()) put("ssr_protocol", ssrProto)
            if (obfs.isNotEmpty()) put("ssr_obfs", obfs)
            if (!groupDecoded.isNullOrBlank()) put("group", groupDecoded)
        }

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.SHADOWSOCKSR,
            server = hostRaw,
            port = port,
            credential = password,
            method = method,
            obfs = obfs.takeIf { it.isNotEmpty() },
            transport = TransportType.TCP,
            security = SecurityType.NONE,
            remark = remarkDecoded.trim(),
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

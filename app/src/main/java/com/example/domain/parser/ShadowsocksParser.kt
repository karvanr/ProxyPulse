package com.example.domain.parser

import com.example.core.i18n.SearchNormalizer
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses `ss://` URIs in:
 * 1. SIP002 format: `ss://<base64(method:password)>@host:port?plugin=...#remark`
 * 2. Plain userinfo format: `ss://method:password@host:port#remark`
 * 3. Legacy full-Base64 format: `ss://<base64(method:password@host:port)>#remark`
 */
object ShadowsocksParser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("ss://", ignoreCase = true)) return null

        val bodyWithExtras = trimmed.substring(5)
        if (bodyWithExtras.isEmpty()) return null

        val fragIdx = bodyWithExtras.indexOf('#')
        val remark = if (fragIdx >= 0) {
            SearchNormalizer.percentDecodeUtf8(
                bodyWithExtras.substring(fragIdx + 1),
                plusAsSpace = false
            ).trim()
        } else {
            ""
        }
        val beforeFrag = if (fragIdx >= 0) bodyWithExtras.substring(0, fragIdx) else bodyWithExtras

        val queryIdx = beforeFrag.indexOf('?')
        val queryString = if (queryIdx >= 0) beforeFrag.substring(queryIdx + 1) else ""
        val authorityAndPath = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag
        if (authorityAndPath.isEmpty()) return null

        val queryParams = UriParseHelpers.parseQueryParams(queryString)

        val method: String
        val password: String
        val host: String
        val port: Int

        val atIdx = authorityAndPath.lastIndexOf('@')
        if (atIdx >= 0) {
            // SIP002 or plain userinfo format (strip any trailing path after host:port only)
            val rawUserInfo = authorityAndPath.substring(0, atIdx)
            val rawHostPort = authorityAndPath.substring(atIdx + 1).substringBefore('/')
            if (rawUserInfo.isEmpty()) return null

            val parsedHostPort = UriParseHelpers.parseHostPort(rawHostPort) ?: return null
            host = parsedHostPort.first
            port = parsedHostPort.second

            val decodedOrPlain = if (rawUserInfo.contains(':')) {
                SearchNormalizer.percentDecodeUtf8(rawUserInfo, plusAsSpace = false)
            } else {
                UriParseHelpers.decodeBase64Flexible(rawUserInfo) ?: return null
            }
            val colonIdx = decodedOrPlain.indexOf(':')
            if (colonIdx <= 0) return null
            method = decodedOrPlain.substring(0, colonIdx).trim()
            password = decodedOrPlain.substring(colonIdx + 1)
        } else {
            // Legacy full-Base64 ss://<base64(method:password@host:port)>#remark
            // Decoded BEFORE any '/' splitting because standard Base64 may contain '/'.
            val decoded = UriParseHelpers.decodeBase64Flexible(authorityAndPath) ?: return null
            val innerAtIdx = decoded.lastIndexOf('@')
            if (innerAtIdx <= 0) return null
            val creds = decoded.substring(0, innerAtIdx)
            val hostPort = decoded.substring(innerAtIdx + 1)
            val colonIdx = creds.indexOf(':')
            if (colonIdx <= 0) return null
            method = creds.substring(0, colonIdx).trim()
            password = creds.substring(colonIdx + 1)
            val parsedHostPort = UriParseHelpers.parseHostPort(hostPort) ?: return null
            host = parsedHostPort.first
            port = parsedHostPort.second
        }

        if (method.isEmpty() || password.isEmpty()) return null

        val pluginRaw = queryParams["plugin"]?.let { SearchNormalizer.percentDecodeUtf8(it) }
        val extra = if (!pluginRaw.isNullOrBlank()) mapOf("plugin" to pluginRaw) else emptyMap()

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.SHADOWSOCKS,
            server = host,
            port = port,
            credential = password,
            method = method,
            transport = TransportType.TCP,
            security = SecurityType.NONE,
            remark = remark,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

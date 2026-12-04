package com.example.domain.parser

import com.example.core.i18n.SearchNormalizer
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType

/**
 * Parses SOCKS5 URIs in standard and Telegram link formats:
 * - `socks://user:pass@host:port#remark`
 * - `socks://base64(user:pass)@host:port#remark`
 * - `socks5://[user:pass@]host:port#remark`
 * - `tg://socks?server=host&port=1080&user=...&pass=...`
 * - `https://t.me/socks?server=host&port=1080&user=...&pass=...`
 */
object Socks5Parser {

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase()

        if (lower.startsWith("tg://socks") ||
            lower.startsWith("https://t.me/socks") ||
            lower.startsWith("http://t.me/socks")
        ) {
            return parseTelegramSocks(trimmed, sourceId, sourceName, discoveredAtMs)
        }

        if (!lower.startsWith("socks://") &&
            !lower.startsWith("socks5://") &&
            !lower.startsWith("socks5h://")
        ) {
            return null
        }

        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        val authority = UriParseHelpers.parseAuthority(split.authority, requireUserInfo = false) ?: return null

        var username = ""
        var password = ""
        if (authority.userInfo.isNotEmpty()) {
            val decodedOrPlain = if (authority.userInfo.contains(':')) {
                authority.userInfo
            } else {
                UriParseHelpers.decodeBase64Flexible(authority.userInfo) ?: authority.userInfo
            }
            val colonIdx = decodedOrPlain.indexOf(':')
            if (colonIdx >= 0) {
                username = decodedOrPlain.substring(0, colonIdx)
                password = decodedOrPlain.substring(colonIdx + 1)
            } else {
                username = decodedOrPlain
            }
        }

        val extra = if (password.isNotEmpty()) mapOf("socks_password" to password) else emptyMap()
        val security = if (split.queryParams["tls"] == "1" || split.queryParams["security"] == "tls") {
            SecurityType.TLS
        } else {
            SecurityType.NONE
        }
        val remark = split.remark.ifBlank { split.queryParams["remarks"].orEmpty() }

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.SOCKS5,
            server = authority.host,
            port = authority.port,
            credential = username,
            transport = TransportType.TCP,
            security = security,
            remark = remark,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }

    private fun parseTelegramSocks(
        trimmed: String,
        sourceId: Long?,
        sourceName: String,
        discoveredAtMs: Long
    ): ProxyConfig? {
        val queryIdx = trimmed.indexOf('?')
        if (queryIdx < 0) return null
        val beforeFrag = trimmed.substring(queryIdx + 1).substringBefore('#')
        val frag = trimmed.substringAfter('#', "")
            .let { SearchNormalizer.percentDecodeUtf8(it, plusAsSpace = false).trim() }
        val params = UriParseHelpers.parseQueryParams(beforeFrag)

        val server = params["server"]?.trim()?.takeIf { it.isNotEmpty() && !it.contains(Regex("\\s")) }
            ?: return null
        val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val username = params["user"]?.trim().orEmpty()
        val password = params["pass"]?.trim().orEmpty()
        val extra = if (password.isNotEmpty()) mapOf("socks_password" to password) else emptyMap()

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.SOCKS5,
            server = server,
            port = port,
            credential = username,
            transport = TransportType.TCP,
            security = SecurityType.NONE,
            remark = frag,
            rawUri = trimmed,
            extraParams = extra
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }
}

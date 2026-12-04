package com.example.domain.parser

import com.example.domain.model.TelegramProxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Extracts and parses Telegram MTProto proxies (`tg://proxy?...` and `https://t.me/proxy?...`).
 * These entries are stored and surfaced separately as Telegram proxies and are NEVER converted
 * into VLESS/VMess/VPN configs or passed to sing-box.
 */
object TelegramMtProtoParser {

    private val MTPROTO_URI_REGEX = Regex(
        """(?i)(?:tg://proxy\?|https?://t\.me/proxy\?)[^\s<>"'`{}|\\^]+"""
    )

    fun extractAll(
        rawInput: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): List<TelegramProxy> {
        if (rawInput.isBlank()) return emptyList()
        val seen = HashSet<String>()
        val results = ArrayList<TelegramProxy>()
        for (match in MTPROTO_URI_REGEX.findAll(rawInput)) {
            val cleaned = match.value.trimEnd(')', ',', ';', '.')
            val parsed = parseSingle(cleaned, sourceId, sourceName, discoveredAtMs) ?: continue
            if (seen.add(parsed.normalizedHash)) {
                results.add(parsed)
            }
        }
        return results
    }

    fun parseSingle(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): TelegramProxy? {
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("tg://proxy?") &&
            !lower.startsWith("https://t.me/proxy?") &&
            !lower.startsWith("http://t.me/proxy?")
        ) {
            return null
        }

        val queryIdx = trimmed.indexOf('?')
        if (queryIdx < 0) return null
        val beforeFrag = trimmed.substring(queryIdx + 1).substringBefore('#')
        val params = UriParseHelpers.parseQueryParams(beforeFrag)

        val server = params["server"]?.trim()
            ?.removePrefix("[")?.removeSuffix("]")
            ?.takeIf { it.isNotEmpty() && !it.contains(Regex("\\s")) }
            ?: return null
        val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val secret = params["secret"]?.trim()
            ?.takeIf { it.isNotEmpty() && it.length in 16..512 && !it.contains(Regex("\\s")) }
            ?: return null

        val normalizedHash = computeHash(server, port, secret)
        val remark = "$server:$port"

        return TelegramProxy(
            normalizedHash = normalizedHash,
            server = server,
            port = port,
            secret = secret,
            remark = remark,
            sourceId = sourceId,
            sourceName = sourceName,
            discoveredAtMs = discoveredAtMs,
            rawUri = "tg://proxy?server=$server&port=$port&secret=$secret"
        )
    }

    private fun computeHash(server: String, port: Int, secret: String): String {
        val canonical = "tg-mtproto|${server.lowercase(Locale.ROOT)}|$port|${secret.lowercase(Locale.ROOT)}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

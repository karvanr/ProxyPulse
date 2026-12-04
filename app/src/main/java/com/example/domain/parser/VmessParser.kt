package com.example.domain.parser

import com.example.core.i18n.SearchNormalizer
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parses `vmess://` links in both standard V2RayN Base64-JSON format and modern URI query format.
 */
object VmessParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(
        rawUri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("vmess://", ignoreCase = true)) return null
        val body = trimmed.substring(8).trim()
        if (body.isEmpty()) return null

        val hashIdx = body.indexOf('#')
        val beforeFragment = if (hashIdx >= 0) body.substring(0, hashIdx) else body

        // Format A: URI-style vmess://uuid@host:port?type=...#remark
        if (beforeFragment.contains('@')) {
            return parseUriStyle(trimmed, sourceId, sourceName, discoveredAtMs)
        }

        // Format B: Standard V2RayN Base64 JSON (may optionally carry trailing #remark)
        val b64Part = beforeFragment
        val trailingRemark = if (hashIdx >= 0) {
            SearchNormalizer.percentDecodeUtf8(body.substring(hashIdx + 1)).trim()
        } else {
            ""
        }

        val decodedJson = UriParseHelpers.decodeBase64Flexible(b64Part) ?: return null
        val obj = try {
            json.parseToJsonElement(decodedJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null

        val server = obj.str("add")?.trim().orEmpty()
        val port = obj.intVal("port") ?: return null
        val uuid = obj.str("id")?.trim().orEmpty()
        if (server.isEmpty() || port !in 1..65535 || uuid.isEmpty()) return null

        val rawPs = obj.str("ps").orEmpty()
        val remark = SearchNormalizer.percentDecodeUtf8(rawPs).trim().ifEmpty { trailingRemark }
        val transport = TransportType.fromWire(obj.str("net"))
        val tlsField = obj.str("tls")?.trim()?.lowercase()
        val security = when (tlsField) {
            "tls", "xtls", "1", "true" -> SecurityType.TLS
            "reality" -> SecurityType.REALITY
            else -> SecurityType.NONE
        }
        val allowInsecure = UriParseHelpers.parseTruthyBoolean(obj.str("allowInsecure")) ||
            UriParseHelpers.parseTruthyBoolean(obj.str("skip-cert-verify"))

        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.VMESS,
            server = server,
            port = port,
            credential = uuid,
            method = obj.str("scy") ?: obj.str("security") ?: "auto",
            transport = transport,
            security = security,
            sni = obj.str("sni")?.takeIf { it.isNotBlank() },
            host = obj.str("host")?.takeIf { it.isNotBlank() },
            path = obj.str("path")?.takeIf { it.isNotBlank() },
            serviceName = obj.str("serviceName")?.takeIf { it.isNotBlank() }
                ?: if (transport == TransportType.GRPC) obj.str("path")?.takeIf { it.isNotBlank() } else null,
            fingerprint = obj.str("fp")?.takeIf { it.isNotBlank() },
            alpn = UriParseHelpers.parseAlpn(obj.str("alpn")),
            allowInsecure = allowInsecure,
            headerType = obj.str("type")?.takeIf { it.isNotBlank() },
            alterId = obj.intVal("aid") ?: 0,
            remark = remark,
            rawUri = trimmed
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }

    private fun parseUriStyle(
        trimmed: String,
        sourceId: Long?,
        sourceName: String,
        discoveredAtMs: Long
    ): ProxyConfig? {
        val split = UriParseHelpers.splitStandardUri(trimmed) ?: return null
        val auth = UriParseHelpers.parseAuthority(split.authority, requireUserInfo = true) ?: return null
        val q = split.queryParams
        val transport = TransportType.fromWire(q["type"])
        val security = SecurityType.fromWire(q["security"])
        val partial = ProxyConfig(
            normalizedHash = "",
            protocol = ProxyProtocol.VMESS,
            server = auth.host,
            port = auth.port,
            credential = auth.userInfo,
            method = q["encryption"] ?: "auto",
            transport = transport,
            security = security,
            sni = q["sni"],
            host = q["host"],
            path = q["path"],
            serviceName = q["serviceName"],
            fingerprint = q["fp"],
            alpn = UriParseHelpers.parseAlpn(q["alpn"]),
            allowInsecure = UriParseHelpers.parseTruthyBoolean(q["allowInsecure"]),
            headerType = q["headerType"],
            alterId = q["alterId"]?.toIntOrNull() ?: 0,
            remark = split.remark,
            rawUri = trimmed
        )
        return UriParseHelpers.finalizeConfig(partial, sourceId, sourceName, discoveredAtMs)
    }

    private fun JsonObject.str(key: String): String? {
        val el = this[key] as? JsonPrimitive ?: return null
        return el.contentOrNull
    }

    private fun JsonObject.intVal(key: String): Int? {
        val el = this[key] as? JsonPrimitive ?: return null
        return el.intOrNull ?: el.contentOrNull?.trim()?.toIntOrNull()
    }
}

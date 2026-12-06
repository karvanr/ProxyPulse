package com.example.core.proxy

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates deterministic sing-box JSON configurations for both isolated Stage 2/3 probe
 * instances and full TUN-backed VPN sessions.
 *
 * Target schema version pinned to: **[TARGET_SING_BOX_VERSION]**.
 *
 * ### Schema Assumptions & Version Gating for [TARGET_SING_BOX_VERSION]
 * 1. **TUN `address`**: Always binds dual-stack `["172.19.0.1/30", "fdfe:dcba:9876::1/126"]`
 *    (replacing deprecated `inet4_address`/`inet6_address`). When IPv6 is disabled, keeping the
 *    IPv6 TUN address + `::/0` route prevents OS IPv6 leaks while `route.rules` rejects `::/0`.
 * 2. **Route & DNS rule actions (`action: "hijack-dns"`, `action: "sniff"`, `action: "resolve"`, `action: "reject"`)**:
 *    Uses sing-box 1.11+ rule action syntax (replaces deprecated `"outbound": "dns-out"` and `"block"`).
 * 3. **DNS server format**: Uses sing-box 1.14 typed DNS server format (`"type": "udp"/"local"/"https"`, `"server"`,
 *    `"server_port"`), and `route.default_domain_resolver` (replacing legacy `dns.rules` outbound matches).
 * 4. **Outbound TLS `fragment` / `record_fragment`**: Added in sing-box `1.12.0`, supported in
 *    `1.14.7`. Gated via [supportsTlsFragment].
 * 5. **TCP `headerType=http`**: Xray TCP HTTP header obfuscation is incompatible with sing-box's
 *    HTTP/2 (`"type": "http"`) transport, so we fail fast with [ProxyCoreErrorKind.CONFIG_INVALID].
 * 6. **Hysteria2 `server_ports`**: Converts comma/dash URI port lists (`443,5000-6000` -> `443:443`, `5000:6000`).
 * 7. **`TransportType.XHTTP` (`splithttp`), `KCP`, `QUIC` (on VMess/VLESS/Trojan)**: Not supported in
 *    standard sing-box 1.14.7; fail fast with [ProxyCoreErrorKind.CONFIG_INVALID].
 */
@Singleton
class SingBoxConfigBuilder(
    val targetVersion: String = TARGET_SING_BOX_VERSION
) {

    @Inject
    constructor() : this(TARGET_SING_BOX_VERSION)

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = false
    }

    /**
     * TLS fragmentation fields (`tls.fragment`, `tls.fragment_fallback_delay`, `tls.record_fragment`)
     * were introduced in sing-box 1.12.0 and fail strict config validation on 1.11.x.
     */
    fun supportsTlsFragment(version: String = targetVersion): Boolean {
        val parts = version.substringBefore('-').split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: return false
        return major > 1 || (major == 1 && minor >= 12)
    }

    /**
     * Builds an isolated probe configuration binding a local SOCKS5 inbound on [listenHost]:[socksPort]
     * that forwards directly through [config]'s outbound without touching TUN or Android VpnService.
     */
    fun buildProbeConfig(
        config: ProxyConfig,
        socksPort: Int,
        listenHost: String = "127.0.0.1",
        primaryDns: String = "1.1.1.1",
        fallbackDns: String = "8.8.8.8",
        enableIpv6: Boolean = false,
        cacheFilePath: String? = null
    ): String {
        val outbound = buildProxyOutbound(config, enableTlsFragment = false)

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("disabled", true)
                put("level", "error")
            })
            if (!cacheFilePath.isNullOrBlank()) {
                put("experimental", buildDisabledCacheExperimentalBlock(cacheFilePath))
            }
            put("dns", buildDnsBlock(primaryDns, fallbackDns, enableIpv6, dnsLeakPrevention = false))
            put("inbounds", buildJsonArray {
                add(buildJsonObject {
                    put("type", "socks")
                    put("tag", TAG_SOCKS_IN)
                    put("listen", listenHost)
                    put("listen_port", socksPort)
                })
            })
            put("outbounds", buildJsonArray {
                add(outbound)
                add(buildDirectOutbound())
            })
            put("route", buildJsonObject {
                put("default_domain_resolver", TAG_DNS_DIRECT)
                put("final", TAG_PROXY_OUT)
                put("rules", buildJsonArray {
                    add(buildJsonObject {
                        put("action", "resolve")
                        put("strategy", if (enableIpv6) "prefer_ipv4" else "ipv4_only")
                    })
                })
            })
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Builds a full TUN VPN sing-box configuration for [config] and [vpnConfig].
     */
    fun buildVpnConfig(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        cacheFilePath: String? = null
    ): String {
        val outbound = buildProxyOutbound(
            config = config,
            enableTlsFragment = vpnConfig.enableTlsFragment,
            overrideFingerprint = vpnConfig.overrideFingerprint
        )

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("level", "warn")
                put("timestamp", true)
            })
            if (!cacheFilePath.isNullOrBlank()) {
                put("experimental", buildDisabledCacheExperimentalBlock(cacheFilePath))
            }
            put(
                "dns",
                buildDnsBlock(
                    primaryDns = vpnConfig.primaryDns,
                    fallbackDns = vpnConfig.fallbackDns,
                    enableIpv6 = vpnConfig.enableIpv6,
                    dnsLeakPrevention = vpnConfig.dnsLeakPrevention
                )
            )
            put("inbounds", buildJsonArray {
                add(buildTunInbound(vpnConfig))
            })
            put("outbounds", buildJsonArray {
                add(outbound)
                add(buildDirectOutbound())
            })
            put("route", buildVpnRouteBlock(vpnConfig))
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    private fun buildDisabledCacheExperimentalBlock(cacheFilePath: String): JsonObject {
        return buildJsonObject {
            put("cache_file", buildJsonObject {
                put("enabled", false)
                put("path", cacheFilePath)
                put("store_fakeip", false)
                put("store_rdrc", false)
            })
        }
    }

    private fun buildTunInbound(vpnConfig: VpnTunnelConfig): JsonObject {
        return buildJsonObject {
            put("type", "tun")
            put("tag", TAG_TUN_IN)
            put("address", buildJsonArray {
                add(JsonPrimitive("${TunInterfaceOptions.DEFAULT_TUN_IPV4}/${TunInterfaceOptions.DEFAULT_TUN_IPV4_PREFIX}"))
                // Always bind IPv6 TUN address so ::/0 routes into TUN even when enableIpv6 = false;
                // route.rules rejects ::/0 when IPv6 is disabled.
                add(JsonPrimitive("${TunInterfaceOptions.DEFAULT_TUN_IPV6}/${TunInterfaceOptions.DEFAULT_TUN_IPV6_PREFIX}"))
            })
            put("mtu", vpnConfig.mtu.coerceIn(1280, 9000))
            put("auto_route", true)
            put("strict_route", vpnConfig.dnsLeakPrevention)
            put("stack", "gvisor")
            if (vpnConfig.splitTunnelMode == SplitTunnelMode.INCLUDE_ONLY && vpnConfig.splitTunnelPackages.isNotEmpty()) {
                put("include_package", buildJsonArray {
                    vpnConfig.splitTunnelPackages.sorted().forEach { add(JsonPrimitive(it)) }
                })
            } else if (vpnConfig.splitTunnelMode == SplitTunnelMode.EXCLUDE_SELECTED && vpnConfig.splitTunnelPackages.isNotEmpty()) {
                put("exclude_package", buildJsonArray {
                    vpnConfig.splitTunnelPackages.sorted().forEach { add(JsonPrimitive(it)) }
                })
            }
        }
    }

    private fun buildDnsBlock(
        primaryDns: String,
        fallbackDns: String,
        enableIpv6: Boolean,
        dnsLeakPrevention: Boolean
    ): JsonObject {
        val cleanPrimary = primaryDns.trim().ifEmpty { "1.1.1.1" }
        val cleanFallback = fallbackDns.trim().ifEmpty { "8.8.8.8" }
        val fallbackAddress = if (dnsLeakPrevention) cleanFallback else "local"
        val fallbackNeedsResolver = dnsLeakPrevention && dnsAddressNeedsResolver(cleanFallback)

        return buildJsonObject {
            put("servers", buildJsonArray {
                add(
                    buildTypedDnsServerObject(
                        tag = TAG_DNS_PROXY,
                        rawAddress = cleanPrimary,
                        detour = TAG_PROXY_OUT,
                        domainResolver = TAG_DNS_DIRECT
                    )
                )
                add(
                    buildTypedDnsServerObject(
                        tag = TAG_DNS_DIRECT,
                        rawAddress = fallbackAddress,
                        domainResolver = if (fallbackNeedsResolver) TAG_DNS_BOOTSTRAP_LOCAL else null
                    )
                )
                if (fallbackNeedsResolver) {
                    add(
                        buildTypedDnsServerObject(
                            tag = TAG_DNS_BOOTSTRAP_LOCAL,
                            rawAddress = "local"
                        )
                    )
                }
            })
            put("final", TAG_DNS_PROXY)
            put("strategy", if (enableIpv6) "prefer_ipv4" else "ipv4_only")
        }
    }

    private fun buildVpnRouteBlock(vpnConfig: VpnTunnelConfig): JsonObject {
        return buildJsonObject {
            put("auto_detect_interface", true)
            put("default_domain_resolver", TAG_DNS_DIRECT)
            put("final", TAG_PROXY_OUT)
            put("rules", buildJsonArray {
                add(buildJsonObject {
                    put("action", "sniff")
                })
                add(buildJsonObject {
                    put("protocol", "dns")
                    put("action", "hijack-dns")
                })
                add(buildJsonObject {
                    put("ip_is_private", true)
                    put("outbound", TAG_DIRECT_OUT)
                })
                if (!vpnConfig.enableIpv6) {
                    add(buildJsonObject {
                        put("ip_cidr", buildJsonArray { add(JsonPrimitive("::/0")) })
                        put("action", "reject")
                    })
                }
            })
        }
    }

    private fun buildDirectOutbound(): JsonObject = buildJsonObject {
        put("type", "direct")
        put("tag", TAG_DIRECT_OUT)
    }

    private fun buildProxyOutbound(
        config: ProxyConfig,
        enableTlsFragment: Boolean,
        overrideFingerprint: String? = null
    ): JsonObject {
        if (config.server.isBlank() || config.port !in 1..65535) {
            throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "Invalid server host or port for ${config.protocol}"
            )
        }
        return when (config.protocol) {
            ProxyProtocol.VMESS -> buildVmessOutbound(config, enableTlsFragment, overrideFingerprint)
            ProxyProtocol.VLESS -> buildVlessOutbound(config, enableTlsFragment, overrideFingerprint)
            ProxyProtocol.TROJAN -> buildTrojanOutbound(config, enableTlsFragment, overrideFingerprint)
            ProxyProtocol.SHADOWSOCKS -> buildShadowsocksOutbound(config)
            ProxyProtocol.SHADOWSOCKSR -> throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "ShadowsocksR (ssr://) is not supported in sing-box $targetVersion"
            )
            ProxyProtocol.HYSTERIA2 -> buildHysteria2Outbound(config, overrideFingerprint)
            ProxyProtocol.TUIC -> buildTuicOutbound(config)
            ProxyProtocol.SOCKS5 -> buildSocksOutbound(config)
        }
    }

    private fun buildSocksOutbound(config: ProxyConfig): JsonObject {
        val password = config.extraParams["socks_password"]?.takeIf { it.isNotEmpty() }
        return buildJsonObject {
            put("type", "socks")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("version", "5")
            config.credential.takeIf { it.isNotEmpty() }?.let { put("username", it) }
            password?.let { put("password", it) }
        }
    }

    private fun buildVmessOutbound(
        config: ProxyConfig,
        enableTlsFragment: Boolean,
        overrideFingerprint: String?
    ): JsonObject {
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "VMess UUID is empty")
        }
        validateTcpBasedTransport(config)
        return buildJsonObject {
            put("type", "vmess")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("uuid", config.credential)
            put("security", config.method?.takeIf { it.isNotBlank() } ?: "auto")
            put("alter_id", config.alterId.coerceAtLeast(0))
            buildTlsObject(config, enableTlsFragment, overrideFingerprint)?.let { put("tls", it) }
            buildTransportObject(config)?.let { put("transport", it) }
        }
    }

    private fun buildVlessOutbound(
        config: ProxyConfig,
        enableTlsFragment: Boolean,
        overrideFingerprint: String?
    ): JsonObject {
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "VLESS UUID is empty")
        }
        validateTcpBasedTransport(config)
        return buildJsonObject {
            put("type", "vless")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("uuid", config.credential)
            config.flow?.takeIf { it.isNotBlank() }?.let { put("flow", it) }
            put("packet_encoding", "xudp")
            buildTlsObject(config, enableTlsFragment, overrideFingerprint)?.let { put("tls", it) }
            buildTransportObject(config)?.let { put("transport", it) }
        }
    }

    private fun buildTrojanOutbound(
        config: ProxyConfig,
        enableTlsFragment: Boolean,
        overrideFingerprint: String?
    ): JsonObject {
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "Trojan password is empty")
        }
        validateTcpBasedTransport(config)
        return buildJsonObject {
            put("type", "trojan")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("password", config.credential)
            buildTlsObject(config, enableTlsFragment, overrideFingerprint)?.let { put("tls", it) }
            buildTransportObject(config)?.let { put("transport", it) }
        }
    }

    private fun buildShadowsocksOutbound(config: ProxyConfig): JsonObject {
        val method = config.method?.takeIf { it.isNotBlank() }
            ?: throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "Shadowsocks method is empty")
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "Shadowsocks password is empty")
        }
        val rawPlugin = config.extraParams["plugin"]?.trim()
        val (pluginName, pluginOpts) = parseShadowsocksPlugin(rawPlugin)
        return buildJsonObject {
            put("type", "shadowsocks")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("method", method)
            put("password", config.credential)
            pluginName?.let { put("plugin", it) }
            pluginOpts?.let { put("plugin_opts", it) }
        }
    }

    private fun buildHysteria2Outbound(
        config: ProxyConfig,
        overrideFingerprint: String?
    ): JsonObject {
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "Hysteria2 password is empty")
        }
        val mportSpec = config.extraParams["mport"]?.trim()?.takeIf { it.isNotEmpty() }
        val serverPorts = mportSpec?.let(::normalizeHysteriaServerPorts)
        return buildJsonObject {
            put("type", "hysteria2")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            if (serverPorts != null && serverPorts.size > 1) {
                put("server_ports", buildJsonArray {
                    serverPorts.forEach { add(JsonPrimitive(it)) }
                })
            } else {
                put("server_port", config.port)
            }
            config.upMbps?.takeIf { it > 0 }?.let { put("up_mbps", it) }
            config.downMbps?.takeIf { it > 0 }?.let { put("down_mbps", it) }
            if (!config.obfs.isNullOrBlank()) {
                put("obfs", buildJsonObject {
                    put("type", config.obfs)
                    config.obfsPassword?.takeIf { it.isNotBlank() }?.let { put("password", it) }
                })
            }
            put("password", config.credential)
            put("tls", buildJsonObject {
                put("enabled", true)
                put("server_name", config.sni?.takeIf { it.isNotBlank() } ?: config.server)
                if (config.allowInsecure) put("insecure", true)
                if (config.alpn.isNotEmpty()) {
                    put("alpn", buildJsonArray { config.alpn.forEach { add(JsonPrimitive(it)) } })
                }
                val fp = overrideFingerprint?.takeIf { it.isNotBlank() } ?: config.fingerprint
                if (!fp.isNullOrBlank()) {
                    put("utls", buildJsonObject {
                        put("enabled", true)
                        put("fingerprint", fp)
                    })
                }
            })
        }
    }

    private fun buildTuicOutbound(config: ProxyConfig): JsonObject {
        if (config.credential.isBlank()) {
            throw ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "TUIC UUID is empty")
        }
        val password = config.extraParams["tuic_password"]?.takeIf { it.isNotEmpty() }
        val disableSni = config.extraParams["disable_sni"]?.equals("true", ignoreCase = true) == true ||
            config.extraParams["disable_sni"] == "1"
        return buildJsonObject {
            put("type", "tuic")
            put("tag", TAG_PROXY_OUT)
            put("server", config.server)
            put("server_port", config.port)
            put("uuid", config.credential)
            password?.let { put("password", it) }
            put("congestion_control", config.congestionControl?.takeIf { it.isNotBlank() } ?: "bbr")
            put("udp_relay_mode", config.udpRelayMode?.takeIf { it.isNotBlank() } ?: "native")
            put("tls", buildJsonObject {
                put("enabled", true)
                if (!disableSni) {
                    put("server_name", config.sni?.takeIf { it.isNotBlank() } ?: config.server)
                }
                if (config.allowInsecure) put("insecure", true)
                if (config.alpn.isNotEmpty()) {
                    put("alpn", buildJsonArray { config.alpn.forEach { add(JsonPrimitive(it)) } })
                }
            })
        }
    }

    private fun buildTlsObject(
        config: ProxyConfig,
        enableTlsFragment: Boolean,
        overrideFingerprint: String?
    ): JsonObject? {
        if (config.security == SecurityType.NONE) return null
        if (config.security == SecurityType.UNKNOWN) {
            throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "Unsupported security layer: ${config.security}"
            )
        }
        if (config.security == SecurityType.REALITY && config.publicKey.isNullOrBlank()) {
            throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "Reality security requires non-empty publicKey (pbk)"
            )
        }
        val resolvedSni = config.sni?.takeIf { it.isNotBlank() }
            ?: config.host?.takeIf { it.isNotBlank() }
            ?: config.server
        val resolvedFp = overrideFingerprint?.takeIf { it.isNotBlank() }
            ?: config.fingerprint?.takeIf { it.isNotBlank() }
            ?: if (config.security == SecurityType.REALITY) "chrome" else null

        return buildJsonObject {
            put("enabled", true)
            put("server_name", resolvedSni)
            if (config.allowInsecure && config.security != SecurityType.REALITY) {
                put("insecure", true)
            }
            if (config.alpn.isNotEmpty()) {
                put("alpn", buildJsonArray { config.alpn.forEach { add(JsonPrimitive(it)) } })
            }
            if (resolvedFp != null) {
                put("utls", buildJsonObject {
                    put("enabled", true)
                    put("fingerprint", resolvedFp)
                })
            }
            if (config.security == SecurityType.REALITY) {
                put("reality", buildJsonObject {
                    put("enabled", true)
                    put("public_key", config.publicKey.orEmpty())
                    config.shortId?.takeIf { it.isNotBlank() }?.let { put("short_id", it) }
                })
            }
            if (enableTlsFragment && config.security == SecurityType.TLS && supportsTlsFragment()) {
                put("fragment", true)
                put("fragment_fallback_delay", "500ms")
                put("record_fragment", false)
            }
        }
    }

    private fun buildTransportObject(config: ProxyConfig): JsonObject? {
        return when (config.transport) {
            TransportType.TCP -> {
                if (config.headerType.equals("http", ignoreCase = true)) {
                    throw ProxyCoreException(
                        ProxyCoreErrorKind.CONFIG_INVALID,
                        "TCP HTTP header obfuscation (headerType=http) is not supported in sing-box $targetVersion"
                    )
                }
                null
            }
            TransportType.WS -> buildJsonObject {
                put("type", "ws")
                put("path", config.path?.takeIf { it.isNotBlank() } ?: "/")
                val hostHeader = config.host?.takeIf { it.isNotBlank() }
                    ?: config.sni?.takeIf { it.isNotBlank() }
                if (hostHeader != null) {
                    put("headers", buildJsonObject {
                        put("Host", hostHeader)
                    })
                }
            }
            TransportType.GRPC -> buildJsonObject {
                put("type", "grpc")
                val svc = config.serviceName?.takeIf { it.isNotBlank() }
                    ?: config.path?.trimStart('/')?.takeIf { it.isNotBlank() }
                    ?: "GunService"
                put("service_name", svc)
            }
            TransportType.HTTP_UPGRADE -> buildJsonObject {
                put("type", "httpupgrade")
                val hostHeader = config.host?.takeIf { it.isNotBlank() }
                    ?: config.sni?.takeIf { it.isNotBlank() }
                hostHeader?.let { put("host", it) }
                put("path", config.path?.takeIf { it.isNotBlank() } ?: "/")
            }
            TransportType.HTTP -> buildJsonObject {
                put("type", "http")
                config.host?.takeIf { it.isNotBlank() }?.let { host ->
                    put("host", buildJsonArray {
                        host.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            .forEach { add(JsonPrimitive(it)) }
                    })
                }
                put("path", config.path?.takeIf { it.isNotBlank() } ?: "/")
            }
            TransportType.XHTTP,
            TransportType.KCP,
            TransportType.QUIC,
            TransportType.UNKNOWN -> throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "Unsupported transport for ${config.protocol} in sing-box $targetVersion: ${config.transport}"
            )
        }
    }

    private fun validateTcpBasedTransport(config: ProxyConfig) {
        when (config.transport) {
            TransportType.TCP -> {
                if (config.headerType.equals("http", ignoreCase = true)) {
                    throw ProxyCoreException(
                        ProxyCoreErrorKind.CONFIG_INVALID,
                        "TCP HTTP header obfuscation (headerType=http) is not supported for ${config.protocol} in sing-box $targetVersion"
                    )
                }
            }
            TransportType.WS,
            TransportType.GRPC,
            TransportType.HTTP_UPGRADE,
            TransportType.HTTP -> Unit
            TransportType.XHTTP,
            TransportType.KCP,
            TransportType.QUIC,
            TransportType.UNKNOWN -> throw ProxyCoreException(
                ProxyCoreErrorKind.CONFIG_INVALID,
                "Transport ${config.transport} is not supported for ${config.protocol} in sing-box $targetVersion"
            )
        }
    }

    private fun parseShadowsocksPlugin(rawPlugin: String?): Pair<String?, String?> {
        if (rawPlugin.isNullOrBlank()) return null to null
        val semiIdx = rawPlugin.indexOf(';')
        return if (semiIdx > 0) {
            val name = rawPlugin.substring(0, semiIdx).trim().ifEmpty { null }
            val opts = rawPlugin.substring(semiIdx + 1).trim().ifEmpty { null }
            name to opts
        } else {
            rawPlugin to null
        }
    }

    private fun normalizeHysteriaServerPorts(spec: String): List<String> {
        return spec.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { seg ->
                if (seg.contains('-')) {
                    val parts = seg.split('-')
                    if (parts.size == 2) "${parts[0].trim()}:${parts[1].trim()}" else seg
                } else {
                    "$seg:$seg"
                }
            }
    }

    private fun buildTypedDnsServerObject(
        tag: String,
        rawAddress: String,
        detour: String? = null,
        domainResolver: String? = null
    ): JsonObject {
        val trimmed = rawAddress.trim()
        if (trimmed == "local") {
            return buildJsonObject {
                put("tag", tag)
                put("type", "local")
                if (detour != null) put("detour", detour)
            }
        }
        val scheme = if (trimmed.contains("://")) trimmed.substringBefore("://").lowercase() else "udp"
        val remainder = if (trimmed.contains("://")) trimmed.substringAfter("://") else trimmed
        val hostAndPort = remainder.substringBefore('/')
        val path = if (remainder.contains('/')) "/" + remainder.substringAfter('/') else null
        val host: String
        val port: Int
        if (hostAndPort.startsWith('[')) {
            host = hostAndPort.substringAfter('[').substringBefore(']')
            val afterBracket = hostAndPort.substringAfter(']', "")
            port = if (afterBracket.startsWith(':')) {
                afterBracket.substringAfter(':').toIntOrNull() ?: defaultPortForDnsScheme(scheme)
            } else {
                defaultPortForDnsScheme(scheme)
            }
        } else if (hostAndPort.contains(':')) {
            host = hostAndPort.substringBefore(':')
            port = hostAndPort.substringAfter(':').toIntOrNull() ?: defaultPortForDnsScheme(scheme)
        } else {
            host = hostAndPort
            port = defaultPortForDnsScheme(scheme)
        }

        return buildJsonObject {
            put("tag", tag)
            put("type", scheme)
            put("server", host)
            put("server_port", port)
            if (!path.isNullOrBlank()) {
                put("path", path)
            }
            if (detour != null) {
                put("detour", detour)
            }
            if (domainResolver != null && dnsAddressNeedsResolver(host)) {
                put("domain_resolver", domainResolver)
            }
        }
    }

    private fun defaultPortForDnsScheme(scheme: String): Int = when (scheme.lowercase()) {
        "https", "h3" -> 443
        "tls", "quic" -> 853
        else -> 53
    }

    private fun dnsAddressNeedsResolver(rawAddress: String): Boolean {
        val trimmed = rawAddress.trim()
        if (trimmed == "local" ||
            trimmed.startsWith("fakeip://") ||
            trimmed.startsWith("dhcp://") ||
            trimmed.startsWith("rcode://")
        ) {
            return false
        }
        val authorityAndRest = if (trimmed.contains("://")) trimmed.substringAfter("://") else trimmed
        val authority = authorityAndRest.substringBefore('/')
        val host = if (authority.startsWith('[')) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }.trim()
        if (host.isEmpty()) return false
        val isIpv4Literal = host.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
        val isIpv6Literal = host.contains(':')
        return !isIpv4Literal && !isIpv6Literal
    }

    companion object {
        const val TARGET_SING_BOX_VERSION = "1.14.7"

        const val TAG_SOCKS_IN = "socks-in"
        const val TAG_TUN_IN = "tun-in"
        const val TAG_PROXY_OUT = "proxy"
        const val TAG_DIRECT_OUT = "direct"
        const val TAG_DNS_PROXY = "proxy-dns"
        const val TAG_DNS_DIRECT = "direct-dns"
        const val TAG_DNS_BOOTSTRAP_LOCAL = "local-dns"

        /**
         * Returns true if [config] is structurally supported by the embedded sing-box core.
         * Excludes ShadowsocksR (`ssr://`) and unsupported XHTTP/KCP/QUIC/TCP-HTTP transports.
         */
        fun isConfigEngineCompatible(config: ProxyConfig): Boolean {
            if (config.server.isBlank() || config.port !in 1..65535) return false
            return when (config.protocol) {
                ProxyProtocol.SHADOWSOCKSR -> false
                ProxyProtocol.SOCKS5 -> true
                ProxyProtocol.SHADOWSOCKS ->
                    !config.method.isNullOrBlank() && config.credential.isNotBlank()
                ProxyProtocol.HYSTERIA2,
                ProxyProtocol.TUIC -> config.credential.isNotBlank()
                ProxyProtocol.VMESS,
                ProxyProtocol.VLESS,
                ProxyProtocol.TROJAN -> {
                    if (config.credential.isBlank()) return false
                    if (config.security == SecurityType.UNKNOWN) return false
                    if (config.security == SecurityType.REALITY && config.publicKey.isNullOrBlank()) {
                        return false
                    }
                    when (config.transport) {
                        TransportType.TCP -> !config.headerType.equals("http", ignoreCase = true)
                        TransportType.WS,
                        TransportType.GRPC,
                        TransportType.HTTP_UPGRADE,
                        TransportType.HTTP -> true
                        TransportType.XHTTP,
                        TransportType.KCP,
                        TransportType.QUIC,
                        TransportType.UNKNOWN -> false
                    }
                }
            }
        }
    }
}

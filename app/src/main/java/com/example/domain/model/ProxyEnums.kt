package com.example.domain.model

import kotlinx.serialization.Serializable

/** Supported proxy protocols parsed by ProxyPulse and supported by sing-box. */
@Serializable
enum class ProxyProtocol(val scheme: String, val badgeLabel: String) {
    VMESS("vmess", "VMess"),
    VLESS("vless", "VLESS"),
    TROJAN("trojan", "Trojan"),
    SHADOWSOCKS("ss", "SS"),
    SHADOWSOCKSR("ssr", "SSR"),
    HYSTERIA2("hysteria2", "Hy2"),
    TUIC("tuic", "TUIC"),
    SOCKS5("socks5", "SOCKS5");

    companion object {
        fun fromScheme(scheme: String): ProxyProtocol? {
            return when (scheme.lowercase().trim()) {
                "vmess" -> VMESS
                "vless" -> VLESS
                "trojan" -> TROJAN
                "ss", "shadowsocks" -> SHADOWSOCKS
                "ssr", "shadowsocksr" -> SHADOWSOCKSR
                "hysteria2", "hy2" -> HYSTERIA2
                "tuic" -> TUIC
                "socks", "socks5", "socks5h" -> SOCKS5
                else -> null
            }
        }
    }
}

/** Transport layer types used by V2Ray/sing-box protocols. */
@Serializable
enum class TransportType(val wireValue: String) {
    TCP("tcp"),
    WS("ws"),
    GRPC("grpc"),
    HTTP_UPGRADE("httpupgrade"),
    XHTTP("xhttp"),
    HTTP("http"),
    QUIC("quic"),
    KCP("kcp"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(value: String?): TransportType {
            return when (value?.lowercase()?.trim()) {
                null, "", "tcp", "raw" -> TCP
                "ws", "websocket" -> WS
                "grpc" -> GRPC
                "httpupgrade" -> HTTP_UPGRADE
                "xhttp", "splithttp" -> XHTTP
                "h2", "http" -> HTTP
                "quic" -> QUIC
                "kcp", "mkcp" -> KCP
                else -> UNKNOWN
            }
        }
    }
}

/** Security / transport encryption layer. */
@Serializable
enum class SecurityType(val wireValue: String) {
    NONE("none"),
    TLS("tls"),
    REALITY("reality"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(value: String?): SecurityType {
            return when (value?.lowercase()?.trim()) {
                null, "", "none" -> NONE
                "tls", "xtls" -> TLS
                "reality" -> REALITY
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Security risk assessment surfaced in the UI for every config.
 * Publicly collected configs always carry trust considerations; unencrypted
 * or allowInsecure configs receive elevated risk badges.
 */
@Serializable
enum class ConfigRiskLevel {
    /** Encrypted transport (TLS/Reality/AEAD/QUIC) with certificate verification enabled. */
    PUBLIC_TLS_WARNING,
    /** TLS/QUIC enabled, but allowInsecure=true skips certificate verification (MITM risk). */
    INSECURE_TLS,
    /** No outer TLS/Reality encryption (e.g., plain VLESS/VMess TCP/WS or legacy cipher). */
    PUBLIC_UNENCRYPTED_WARNING
}

@Serializable
enum class SourceType {
    TELEGRAM_CHANNEL,
    SUBSCRIPTION_URL,
    RAW_URL,
    MANUAL_CLIPBOARD,
    MANUAL_QR,
    MANUAL_FILE,
    CUSTOM_BACKEND
}

@Serializable
enum class TestStage {
    STAGE1_TCP_TLS,
    STAGE2_REAL_HTTP,
    STAGE3_SPEED
}

/**
 * Granular verification tier for tested configs so TCP reachability is never misrepresented
 * as verified proxy/VPN capability.
 */
@Serializable
enum class VerificationStatus {
    UNTESTED,
    REACHABLE,
    PROTOCOL_VALID,
    VPN_CONNECTABLE,
    FULLY_TESTED,
    FAILED
}

/**
 * Outcome category for test results and runs.
 * Explicitly separates external preconditions (NO_NETWORK, CORE_UNAVAILABLE) from server failures (CONFIG_DEAD).
 */
@Serializable
enum class TestOutcomeStatus {
    SUCCESS,
    CONFIG_DEAD,
    CORE_UNAVAILABLE,
    NO_NETWORK,
    CANCELLED
}

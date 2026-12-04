package com.example.vpn

import com.example.domain.model.ProxyConfig

enum class SwitchReason {
    MANUAL,
    AUTO_HEALTH_DEGRADED,
    CURRENT_FAILED
}

enum class VpnErrorReason {
    PERMISSION_REQUIRED,
    CORE_UNAVAILABLE,
    CONFIG_INVALID,
    START_FAILED,
    TUN_OPEN_FAILED,
    NO_VALID_CONFIG
}

/**
 * Single source of truth for the active VPN connection lifecycle, observed by UI, notifications,
 * and Quick Settings Tile via a singleton `StateFlow<VpnState>`.
 */
sealed interface VpnState {
    data object Disconnected : VpnState

    data class Connecting(
        val config: ProxyConfig,
        val startedAtMs: Long
    ) : VpnState

    data class Connected(
        val config: ProxyConfig,
        val connectedAtMs: Long,
        val bytesUp: Long = 0L,
        val bytesDown: Long = 0L,
        val speedUpBps: Long = 0L,
        val speedDownBps: Long = 0L,
        val killSwitchActive: Boolean = false
    ) : VpnState

    data class Switching(
        val fromConfig: ProxyConfig?,
        val toConfig: ProxyConfig,
        val reason: SwitchReason,
        val killSwitchHoldingTun: Boolean = true
    ) : VpnState

    data class Error(
        val reason: VpnErrorReason,
        val detail: String? = null,
        val lastConfig: ProxyConfig? = null,
        val killSwitchHoldingTun: Boolean = false
    ) : VpnState
}

sealed interface VpnConnectActionResult {
    data object Started : VpnConnectActionResult
    data class PermissionRequired(val config: ProxyConfig) : VpnConnectActionResult
    data class Rejected(val reason: VpnErrorReason) : VpnConnectActionResult
}

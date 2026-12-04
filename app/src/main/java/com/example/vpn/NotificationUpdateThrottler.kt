package com.example.vpn

import com.example.core.i18n.AppLanguage

/**
 * Rate-limits persistent VPN notification rebuilds for traffic-counter-only ticks to at most once
 * per [minTrafficIntervalMs] (default 1000 ms), while always allowing structural state transitions
 * (`Disconnected`, `Connecting`, `Switching`, `Error`, active config change, kill-switch change)
 * and language changes through immediately.
 */
class NotificationUpdateThrottler(
    private val minTrafficIntervalMs: Long = DEFAULT_MIN_TRAFFIC_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var lastKey: NotificationStateKey? = null
    private var lastEmittedAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun shouldEmit(state: VpnState, language: AppLanguage): Boolean {
        val now = clockMs()
        val key = NotificationStateKey.from(state, language)
        if (lastKey != key || lastEmittedAtMs == Long.MIN_VALUE) {
            lastKey = key
            lastEmittedAtMs = now
            return true
        }
        val elapsed = now - lastEmittedAtMs
        return if (elapsed >= minTrafficIntervalMs) {
            lastEmittedAtMs = now
            true
        } else {
            false
        }
    }

    @Synchronized
    fun reset() {
        lastKey = null
        lastEmittedAtMs = Long.MIN_VALUE
    }

    private data class NotificationStateKey(
        val stateClass: String,
        val configId: Long?,
        val secondaryId: Long?,
        val killSwitch: Boolean,
        val errorReason: VpnErrorReason?,
        val language: AppLanguage
    ) {
        companion object {
            fun from(state: VpnState, language: AppLanguage): NotificationStateKey {
                return when (state) {
                    VpnState.Disconnected -> NotificationStateKey(
                        "Disconnected", null, null, false, null, language
                    )
                    is VpnState.Connecting -> NotificationStateKey(
                        "Connecting", state.config.id, null, false, null, language
                    )
                    is VpnState.Connected -> NotificationStateKey(
                        "Connected", state.config.id, null, state.killSwitchActive, null, language
                    )
                    is VpnState.Switching -> NotificationStateKey(
                        "Switching", state.fromConfig?.id, state.toConfig.id, state.killSwitchHoldingTun, null, language
                    )
                    is VpnState.Error -> NotificationStateKey(
                        "Error", state.lastConfig?.id, null, state.killSwitchHoldingTun, state.reason, language
                    )
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MIN_TRAFFIC_INTERVAL_MS = 1_000L
    }
}

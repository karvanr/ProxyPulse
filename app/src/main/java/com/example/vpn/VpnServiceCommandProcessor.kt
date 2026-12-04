package com.example.vpn

import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.ProxyCoreException
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure host interface bridging [VpnServiceCommandProcessor] to [ProxyVpnService] and
 * [VpnConnectionManager] so all command, sticky-restart, disconnect, and unexpected-exit
 * decisions can be unit-tested without Android Service lifecycle dependencies.
 */
interface VpnServiceCommandHost {
    fun cancelInFlightConnection()
    suspend fun stopProxyCore()
    fun closeTun()
    suspend fun getSettings(): UserSettings
    fun ensureKillSwitchHoldTun(vpnConfig: VpnTunnelConfig)
    fun startTunnel(requestedConfigId: Long?, keepTunOnFailure: Boolean, sessionToken: Long?)
    suspend fun onServiceStopped(
        keepKillSwitch: Boolean,
        errorKind: ProxyCoreErrorKind? = null,
        detail: String? = null,
        lastConfig: ProxyConfig? = null,
        sessionToken: Long? = null
    )
    suspend fun selectReplacementConfig(excludeId: Long?): ProxyConfig?
    suspend fun requestSwitchTo(config: ProxyConfig, reason: SwitchReason)
    fun stopForegroundAndCancelNotification()
    fun stopServiceSelf()
}

data class VpnCommandInput(
    val action: String?,
    val configId: Long = -1L,
    val isExplicitUserStart: Boolean = false,
    val sessionToken: Long? = null,
    val isSystemAlwaysOn: Boolean = false
)

enum class ServiceReturnStickyMode {
    STICKY,
    NOT_STICKY
}

/**
 * Stateless decision processor for [ProxyVpnService] commands, Always-On / `START_STICKY`
 * restarts, and unexpected `sing-box` core terminations.
 *
 * ### Always-On vs `START_STICKY` detection
 * - **API 29+**: `ProxyVpnService` passes `VpnService.isAlwaysOn()` via [VpnCommandInput.isSystemAlwaysOn].
 *   When `true` (and not an explicit app action), we start the tunnel even if `lastRequestedVpnRunning`
 *   is `false`, including after a `null`-intent `START_STICKY` restart.
 * - **API 24–28**: `VpnService.isAlwaysOn()` does not exist; per Android's Always-On VPN docs,
 *   all app-originated intents carry [ProxyVpnService.EXTRA_EXPLICIT_USER_START] (`isExplicitUserStart = true`),
 *   so an unflagged launch with `action == "android.net.VpnService"` is treated as a system
 *   Always-On launch regardless of `lastRequestedVpnRunning`, while a `null`-intent `START_STICKY`
 *   restart honors persisted `lastRequestedVpnRunning`.
 */
class VpnServiceCommandProcessor(
    private val host: VpnServiceCommandHost
) {
    suspend fun handleCommand(input: VpnCommandInput): ServiceReturnStickyMode {
        return when (input.action) {
            ProxyVpnService.ACTION_DISCONNECT -> {
                host.cancelInFlightConnection()
                host.stopProxyCore()
                host.closeTun()
                host.onServiceStopped(
                    keepKillSwitch = false,
                    sessionToken = input.sessionToken
                )
                host.stopForegroundAndCancelNotification()
                host.stopServiceSelf()
                ServiceReturnStickyMode.NOT_STICKY
            }

            ProxyVpnService.ACTION_HOLD_KILL_SWITCH -> {
                host.cancelInFlightConnection()
                host.stopProxyCore()
                val settings = host.getSettings()
                host.ensureKillSwitchHoldTun(settings.toVpnTunnelConfig())
                host.onServiceStopped(
                    keepKillSwitch = true,
                    sessionToken = input.sessionToken
                )
                ServiceReturnStickyMode.STICKY
            }

            ProxyVpnService.ACTION_SWITCH_BEST -> {
                val settings = host.getSettings()
                val target = host.selectReplacementConfig(settings.activeConfigId)
                if (target != null) {
                    host.requestSwitchTo(target, SwitchReason.MANUAL)
                }
                ServiceReturnStickyMode.STICKY
            }

            ProxyVpnService.ACTION_CONNECT,
            ProxyVpnService.ACTION_SWITCH -> {
                host.startTunnel(
                    requestedConfigId = input.configId.takeIf { it > 0L },
                    keepTunOnFailure = true,
                    sessionToken = input.sessionToken
                )
                ServiceReturnStickyMode.STICKY
            }

            ALWAYS_ON_SERVICE_ACTION -> {
                // System Always-On VPN launch (android.net.VpnService action).
                if (!input.isExplicitUserStart) {
                    host.startTunnel(
                        requestedConfigId = null,
                        keepTunOnFailure = true,
                        sessionToken = null
                    )
                }
                ServiceReturnStickyMode.STICKY
            }

            else -> {
                if (input.isSystemAlwaysOn && !input.isExplicitUserStart) {
                    // API 29+ VpnService.isAlwaysOn() is true (e.g. sticky restart of an Always-On VPN)
                    host.startTunnel(
                        requestedConfigId = null,
                        keepTunOnFailure = true,
                        sessionToken = null
                    )
                    ServiceReturnStickyMode.STICKY
                } else {
                    // START_STICKY restart (null intent) or unflagged restart: honor persisted user intent.
                    val settings = host.getSettings()
                    if (!input.isExplicitUserStart && settings.lastRequestedVpnRunning) {
                        host.startTunnel(
                            requestedConfigId = null,
                            keepTunOnFailure = true,
                            sessionToken = null
                        )
                        ServiceReturnStickyMode.STICKY
                    } else if (input.action == null && !settings.lastRequestedVpnRunning) {
                        host.stopForegroundAndCancelNotification()
                        host.stopServiceSelf()
                        ServiceReturnStickyMode.NOT_STICKY
                    } else {
                        ServiceReturnStickyMode.NOT_STICKY
                    }
                }
            }
        }
    }

    suspend fun handleUnexpectedCoreExit(
        error: ProxyCoreException,
        activeConfig: ProxyConfig?,
        sessionToken: Long?
    ) {
        val settings = host.getSettings()
        if (settings.killSwitchEnabled) {
            host.ensureKillSwitchHoldTun(settings.toVpnTunnelConfig())
            host.onServiceStopped(
                keepKillSwitch = true,
                errorKind = error.kind,
                detail = error.message,
                lastConfig = activeConfig,
                sessionToken = sessionToken
            )
        } else {
            host.closeTun()
            host.onServiceStopped(
                keepKillSwitch = false,
                errorKind = error.kind,
                detail = error.message,
                lastConfig = activeConfig,
                sessionToken = sessionToken
            )
            host.stopForegroundAndCancelNotification()
            host.stopServiceSelf()
        }
    }

    companion object {
        const val ALWAYS_ON_SERVICE_ACTION = "android.net.VpnService"
    }
}

/**
 * Bounded, non-blocking teardown helper for [ProxyVpnService.onDestroy].
 * Runs on a process-scoped [CoroutineScope] (never `runBlocking` on the main thread) and places
 * [withTimeoutOrNull] *inside* `withContext(NonCancellable)` so a hung `stopVpn()` is actually
 * timed out and cancelled after [stopTimeoutMs] while `closeTun()` still runs in `finally`.
 */
object VpnServiceDestroyCleanup {
    const val DEFAULT_STOP_TIMEOUT_MS = 2_000L

    fun scheduleDestroyCleanup(
        processScope: CoroutineScope,
        stopTimeoutMs: Long = DEFAULT_STOP_TIMEOUT_MS,
        stopProxyCore: suspend () -> Unit,
        closeTun: () -> Unit
    ): Job = processScope.launch {
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(stopTimeoutMs) {
                    stopProxyCore()
                }
            } finally {
                closeTun()
            }
        }
    }
}

package com.example.vpn

import android.content.Context
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class TunnelHealthUnavailableReason {
    SPLIT_TUNNEL_EXCLUDES_APP
}

sealed interface TunnelHealthStatus {
    data object Idle : TunnelHealthStatus
    data object Monitoring : TunnelHealthStatus
    data class Healthy(val checkedAtMs: Long) : TunnelHealthStatus
    data class Degraded(val consecutiveFailures: Int, val checkedAtMs: Long) : TunnelHealthStatus
    data class Unavailable(val reason: TunnelHealthUnavailableReason) : TunnelHealthStatus
}

sealed interface TunnelProbeCheckOutcome {
    data object NotConnected : TunnelProbeCheckOutcome
    data object SkippedSplitTunnelExcludesApp : TunnelProbeCheckOutcome
    data class Probed(val success: Boolean, val decision: AutoSwitchDecision) : TunnelProbeCheckOutcome
}

/**
 * Periodically verifies end-to-end connectivity **through the active VPN tunnel** and feeds results
 * into [AutoSwitchCoordinator], while publishing [healthStatus] for the UI.
 *
 * ### Split-Tunneling Behavior
 * - Uses a plain [OkHttpClient] (with **zero** `VpnBypassSocketFactory` and **zero** `VpnService.protect()`),
 *   so sockets from our app process automatically route through the VPN TUN whenever our app is
 *   included in the tunnel routing policy.
 * - If `SplitTunnelMode.INCLUDE_ONLY` excludes our app package or `SplitTunnelMode.EXCLUDE_SELECTED`
 *   contains our app package, in-process sockets would bypass TUN onto the physical interface and
 *   produce false positives; in that case [TunnelRoutePolicy.isAppRoutedThroughTunnel] returns `false`,
 *   [healthStatus] transitions to [TunnelHealthStatus.Unavailable] with
 *   [TunnelHealthUnavailableReason.SPLIT_TUNNEL_EXCLUDES_APP], and probing is skipped rather than
 *   feeding misleading direct-network results.
 */
@Singleton
class TunnelHealthMonitor(
    private val vpnConnectionManager: VpnConnectionManager,
    private val autoSwitchCoordinator: AutoSwitchCoordinator,
    private val settingsProvider: suspend () -> UserSettings,
    private val ownPackageName: String,
    private val throughTunnelProbe: suspend (List<String>, Int) -> Boolean = ::defaultThroughTunnelProbe,
    private val probeIntervalMs: Long = DEFAULT_PROBE_INTERVAL_MS,
    private val probeTimeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        vpnConnectionManager: VpnConnectionManager,
        autoSwitchCoordinator: AutoSwitchCoordinator,
        userPreferencesRepository: UserPreferencesRepository
    ) : this(
        vpnConnectionManager = vpnConnectionManager,
        autoSwitchCoordinator = autoSwitchCoordinator,
        settingsProvider = { userPreferencesRepository.getCurrentSettings() },
        ownPackageName = context.packageName
    )

    private val _healthStatus = MutableStateFlow<TunnelHealthStatus>(TunnelHealthStatus.Idle)
    val healthStatus: StateFlow<TunnelHealthStatus> = _healthStatus.asStateFlow()

    @Volatile
    private var consecutiveProbeFailures: Int = 0

    fun startMonitoring(scope: CoroutineScope, initialDelayMs: Long = probeIntervalMs): Job {
        return scope.launch {
            try {
                consecutiveProbeFailures = 0
                val initialSettings = settingsProvider()
                if (!TunnelRoutePolicy.isAppRoutedThroughTunnel(ownPackageName, initialSettings.toVpnTunnelConfig())) {
                    _healthStatus.value = TunnelHealthStatus.Unavailable(
                        TunnelHealthUnavailableReason.SPLIT_TUNNEL_EXCLUDES_APP
                    )
                } else {
                    _healthStatus.value = TunnelHealthStatus.Monitoring
                }
                if (initialDelayMs > 0L) {
                    delay(initialDelayMs)
                }
                while (currentCoroutineContext().isActive) {
                    runSingleCheck()
                    delay(probeIntervalMs)
                }
            } finally {
                consecutiveProbeFailures = 0
                _healthStatus.value = TunnelHealthStatus.Idle
            }
        }
    }

    suspend fun runSingleCheck(): TunnelProbeCheckOutcome {
        if (vpnConnectionManager.vpnState.value !is VpnState.Connected) {
            consecutiveProbeFailures = 0
            _healthStatus.value = TunnelHealthStatus.Idle
            return TunnelProbeCheckOutcome.NotConnected
        }

        val settings = settingsProvider()
        val vpnConfig: VpnTunnelConfig = settings.toVpnTunnelConfig()
        if (!TunnelRoutePolicy.isAppRoutedThroughTunnel(ownPackageName, vpnConfig)) {
            consecutiveProbeFailures = 0
            _healthStatus.value = TunnelHealthStatus.Unavailable(
                TunnelHealthUnavailableReason.SPLIT_TUNNEL_EXCLUDES_APP
            )
            return TunnelProbeCheckOutcome.SkippedSplitTunnelExcludesApp
        }

        val urls = settings.baselineProbeUrls.ifEmpty { UserSettings.DEFAULT_BASELINE_PROBE_URLS }
        val success = throughTunnelProbe(urls, probeTimeoutMs)
        val now = clockMs()
        if (success) {
            consecutiveProbeFailures = 0
            _healthStatus.value = TunnelHealthStatus.Healthy(now)
        } else {
            consecutiveProbeFailures += 1
            _healthStatus.value = TunnelHealthStatus.Degraded(consecutiveProbeFailures, now)
        }
        val decision = autoSwitchCoordinator.onActiveNodeObservation(success = success)
        return TunnelProbeCheckOutcome.Probed(success = success, decision = decision)
    }

    companion object {
        const val DEFAULT_PROBE_INTERVAL_MS = 30_000L
        const val DEFAULT_PROBE_TIMEOUT_MS = 5_000

        // Shared plain OkHttpClient (NO VpnBypassSocketFactory / NO protect()) so packets traverse
        // the active VPN TUN without creating a new thread pool & connection pool every 30s.
        private val sharedPlainClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        private suspend fun defaultThroughTunnelProbe(urls: List<String>, timeoutMs: Int): Boolean =
            withContext(Dispatchers.IO) {
                val client = sharedPlainClient.newBuilder()
                    .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .build()

                for (url in urls.take(2)) {
                    val req = Request.Builder()
                        .url(url)
                        .header("Cache-Control", "no-cache")
                        .build()
                    val ok = runCatching {
                        client.newCall(req).execute().use { resp -> resp.code == 204 }
                    }.getOrDefault(false)
                    if (ok) return@withContext true
                }
                false
            }
    }
}

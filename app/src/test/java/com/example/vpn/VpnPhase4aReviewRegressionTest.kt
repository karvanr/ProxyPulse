package com.example.vpn

import android.content.Intent
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.bidiWrapForLocale
import com.example.core.proxy.DefaultVpnBypassSocketFactory
import com.example.core.proxy.FakeLibboxRuntime
import com.example.core.proxy.LibboxSetupOptions
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.ProxyCoreException
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.proxy.SingBoxProxyCore
import com.example.core.proxy.SplitTunnelMode
import com.example.core.proxy.TunInterfaceOptions
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Locale

class VpnPhase4aReviewRegressionTest {

    @Test
    fun `VpnServiceCommandProcessor breaks disconnect loop and honors sticky vs always-on restart`() = runTest {
        val fakeHost = FakeCommandHost(UserSettings(lastRequestedVpnRunning = false))
        val processor = VpnServiceCommandProcessor(fakeHost)

        // 1. ACTION_DISCONNECT stops core/TUN, reports onServiceStopped, and does NOT call requestSwitchTo/stopService
        val modeDisconnect = processor.handleCommand(
            VpnCommandInput(action = ProxyVpnService.ACTION_DISCONNECT, isExplicitUserStart = true, sessionToken = 42L)
        )
        assertEquals(ServiceReturnStickyMode.NOT_STICKY, modeDisconnect)
        assertEquals(listOf("cancel", "stopCore", "closeTun", "onServiceStopped:ks=false:tok=42", "cancelNotif", "stopSelf"), fakeHost.events)

        // 2. START_STICKY null intent when lastRequestedVpnRunning = false -> stops itself cleanly
        fakeHost.events.clear()
        val modeStickyOff = processor.handleCommand(VpnCommandInput(action = null))
        assertEquals(ServiceReturnStickyMode.NOT_STICKY, modeStickyOff)
        assertEquals(listOf("cancelNotif", "stopSelf"), fakeHost.events)

        // 3. START_STICKY null intent when lastRequestedVpnRunning = true -> restarts tunnel
        fakeHost.events.clear()
        fakeHost.settings = UserSettings(lastRequestedVpnRunning = true)
        val modeStickyOn = processor.handleCommand(VpnCommandInput(action = null))
        assertEquals(ServiceReturnStickyMode.STICKY, modeStickyOn)
        assertEquals(listOf("startTunnel:id=null"), fakeHost.events)

        // 4. API 24-28 Always-On VPN launch (android.net.VpnService) -> starts tunnel even when lastRequestedVpnRunning = false
        fakeHost.events.clear()
        fakeHost.settings = UserSettings(lastRequestedVpnRunning = false)
        val modeAlwaysOn = processor.handleCommand(
            VpnCommandInput(
                action = VpnServiceCommandProcessor.ALWAYS_ON_SERVICE_ACTION,
                isExplicitUserStart = false,
                isSystemAlwaysOn = false
            )
        )
        assertEquals(ServiceReturnStickyMode.STICKY, modeAlwaysOn)
        assertEquals(listOf("startTunnel:id=null"), fakeHost.events)

        // 5. API 29+ VpnService.isAlwaysOn() on sticky null-intent restart -> starts tunnel even when lastRequestedVpnRunning = false
        fakeHost.events.clear()
        fakeHost.settings = UserSettings(lastRequestedVpnRunning = false)
        val modeApi29AlwaysOn = processor.handleCommand(
            VpnCommandInput(
                action = null,
                isExplicitUserStart = false,
                isSystemAlwaysOn = true
            )
        )
        assertEquals(ServiceReturnStickyMode.STICKY, modeApi29AlwaysOn)
        assertEquals(listOf("startTunnel:id=null"), fakeHost.events)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `VpnServiceDestroyCleanup bounds a hanging stopVpn inside NonCancellable without blocking caller and still closes TUN`() = runTest {
        val processScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val stopEntered = CompletableDeferred<Unit>()
        var stopWasCancelled = false
        var tunClosed = false

        val job = VpnServiceDestroyCleanup.scheduleDestroyCleanup(
            processScope = processScope,
            stopTimeoutMs = 500L,
            stopProxyCore = {
                stopEntered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopWasCancelled = true
                }
            },
            closeTun = { tunClosed = true }
        )

        // Schedule returns immediately without closing TUN synchronously on the main thread
        assertFalse(tunClosed)
        testScheduler.runCurrent()
        stopEntered.await()
        assertFalse(tunClosed)

        // Advancing virtual time past stopTimeoutMs cancels the hung stopVpn() and runs closeTun()
        testScheduler.advanceTimeBy(600L)
        testScheduler.runCurrent()
        job.join()

        assertTrue(stopWasCancelled)
        assertTrue(tunClosed)
        processScope.cancel()
    }

    @Test
    fun `unexpected core exit engages Kill Switch hold TUN when enabled and stops service when disabled`() = runTest {
        val node = sampleConfig(1L, "NodeA", 90)
        val err = ProxyCoreException(ProxyCoreErrorKind.CORE_RUNTIME, "core died")

        // Kill switch enabled -> holds blackhole TUN and does NOT stopSelf
        val ksHost = FakeCommandHost(UserSettings(killSwitchEnabled = true))
        val ksProcessor = VpnServiceCommandProcessor(ksHost)
        ksProcessor.handleUnexpectedCoreExit(err, node, sessionToken = 7L)
        assertEquals(listOf("holdKsTun", "onServiceStopped:ks=true:tok=7"), ksHost.events)

        // Kill switch disabled -> closes TUN, removes notification, and stopsSelf
        val normalHost = FakeCommandHost(UserSettings(killSwitchEnabled = false))
        val normalProcessor = VpnServiceCommandProcessor(normalHost)
        normalProcessor.handleUnexpectedCoreExit(err, node, sessionToken = 8L)
        assertEquals(
            listOf("closeTun", "onServiceStopped:ks=false:tok=8", "cancelNotif", "stopSelf"),
            normalHost.events
        )
    }

    @Test
    fun `TunConfigPlan always adds IPv6 address and default IPv6 route even when enableIpv6 is false`() {
        val cfg = sampleConfig(1L, "NoV6Node", 80)
        val vpnConfig = VpnTunnelConfig(enableIpv6 = false)
        val options = TunInterfaceOptions.fromVpnConfig(vpnConfig)

        assertEquals(TunInterfaceOptions.DEFAULT_TUN_IPV6, options.inet6Address)
        assertTrue(options.inet6Routes.contains("::/0"))
        assertFalse(options.dnsAddresses.contains(TunInterfaceOptions.DEFAULT_TUN_IPV6_DNS))

        val tunnelPlan = TunConfigPlan.forTunnel(cfg, vpnConfig, options)
        assertTrue(tunnelPlan.routes.contains(CidrRoute("0.0.0.0", 0)))
        assertTrue(tunnelPlan.routes.contains(CidrRoute("::", 0)))
        assertTrue(tunnelPlan.addresses.any { it.address == TunInterfaceOptions.DEFAULT_TUN_IPV6 })

        val holdPlan = TunConfigPlan.forKillSwitchHold(vpnConfig)
        assertTrue(holdPlan.routes.contains(CidrRoute("0.0.0.0", 0)))
        assertTrue(holdPlan.routes.contains(CidrRoute("::", 0)))
        assertTrue(holdPlan.addresses.any { it.address == TunInterfaceOptions.DEFAULT_TUN_IPV6 })
    }

    @Test
    fun `TunnelHealthMonitor probes through tunnel, skips when split-tunnel excludes app, and drives auto-switch`() = runTest {
        val ownPkg = "com.aistudio.proxypulse.vxkmqp"
        val nodeA = sampleConfig(1L, "NodeA", 70)
        val nodeB = sampleConfig(2L, "NodeB", 92)
        val dao = InMemoryDao(listOf(nodeA.toEntity(), nodeB.toEntity()))
        val controller = FakeController()
        val core = SingBoxProxyCore(
            libboxRuntime = FakeLibboxRuntime(isAvailable = true),
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") }
        )

        var settings = UserSettings(
            autoSwitchEnabled = true,
            splitTunnelMode = SplitTunnelMode.INCLUDE_ONLY,
            splitTunnelPackages = setOf("org.telegram.messenger")
        )
        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = dao,
            serviceController = controller,
            settingsProvider = { settings },
            persistActiveSession = { _, _ -> }
        )
        manager.connect(nodeA)
        manager.onTunnelEstablished(nodeA, killSwitchActive = false)

        val coordinator = AutoSwitchCoordinator(
            vpnConnectionManager = manager,
            configDao = dao,
            settingsProvider = { settings },
            candidateVerifier = { true }
        )

        var probeCalls = 0
        val monitor = TunnelHealthMonitor(
            vpnConnectionManager = manager,
            autoSwitchCoordinator = coordinator,
            settingsProvider = { settings },
            ownPackageName = ownPkg,
            throughTunnelProbe = { _, _ -> probeCalls++; false }
        )

        // When INCLUDE_ONLY excludes our own app, probe MUST be skipped and healthStatus must report Unavailable
        val skipped = monitor.runSingleCheck()
        assertEquals(TunnelProbeCheckOutcome.SkippedSplitTunnelExcludesApp, skipped)
        assertEquals(
            TunnelHealthStatus.Unavailable(TunnelHealthUnavailableReason.SPLIT_TUNNEL_EXCLUDES_APP),
            monitor.healthStatus.value
        )
        assertEquals(0, probeCalls)

        // When splitTunnelMode = DISABLED, 3 failed probes publish Degraded and trigger AutoSwitch -> NodeB
        settings = settings.copy(splitTunnelMode = SplitTunnelMode.DISABLED, splitTunnelPackages = emptySet())
        val p1 = monitor.runSingleCheck() as TunnelProbeCheckOutcome.Probed
        assertTrue(monitor.healthStatus.value is TunnelHealthStatus.Degraded)
        val p2 = monitor.runSingleCheck() as TunnelProbeCheckOutcome.Probed
        val p3 = monitor.runSingleCheck() as TunnelProbeCheckOutcome.Probed
        assertEquals(3, probeCalls)
        assertTrue(p1.decision is AutoSwitchDecision.WaitingForHysteresis)
        assertTrue(p2.decision is AutoSwitchDecision.WaitingForHysteresis)
        assertTrue(p3.decision is AutoSwitchDecision.Switched)
        assertEquals(2L, (p3.decision as AutoSwitchDecision.Switched).to.id)
    }

    @Test
    fun `NotificationUpdateThrottler throttles traffic counter ticks to 1_sec while allowing state and language changes immediately`() {
        var nowMs = 10_000L
        val throttler = NotificationUpdateThrottler(minTrafficIntervalMs = 1_000L) { nowMs }
        val node = sampleConfig(1L, "NodeA", 90)

        assertTrue(throttler.shouldEmit(VpnState.Connected(node, 1L, bytesDown = 100), AppLanguage.EN))
        nowMs += 200L
        assertFalse(throttler.shouldEmit(VpnState.Connected(node, 1L, bytesDown = 200), AppLanguage.EN))
        nowMs += 799L
        assertFalse(throttler.shouldEmit(VpnState.Connected(node, 1L, bytesDown = 300), AppLanguage.EN))
        nowMs += 1L
        assertTrue(throttler.shouldEmit(VpnState.Connected(node, 1L, bytesDown = 400), AppLanguage.EN))

        // Language change within 100ms emits immediately
        nowMs += 50L
        assertTrue(throttler.shouldEmit(VpnState.Connected(node, 1L, bytesDown = 450), AppLanguage.FA))

        // State transition emits immediately
        nowMs += 50L
        assertTrue(throttler.shouldEmit(VpnState.Disconnected, AppLanguage.FA))
    }

    @Test
    fun `UnderlyingNetworkTracker never lets unvalidated or secondary network displace validated WiFi`() {
        val tracker = UnderlyingNetworkTracker()
        val wifiValidated = NetworkSnapshot(
            networkId = 101L,
            isNotVpn = true,
            hasInternet = true,
            isValidated = true,
            isCaptivePortal = false,
            isNotMetered = true,
            transportRank = NetworkSnapshot.TRANSPORT_WIFI
        )
        val cellUnvalidated = NetworkSnapshot(
            networkId = 202L,
            isNotVpn = true,
            hasInternet = true,
            isValidated = false,
            isCaptivePortal = false,
            isNotMetered = false,
            transportRank = NetworkSnapshot.TRANSPORT_CELLULAR
        )
        val cellValidated = cellUnvalidated.copy(isValidated = true)
        val vpnItself = wifiValidated.copy(networkId = 999L, isNotVpn = false)

        assertEquals(101L, tracker.onAvailableOrUpdated(wifiValidated))
        // Secondary unvalidated cellular arrives later: must NOT displace validated Wi-Fi
        assertEquals(101L, tracker.onAvailableOrUpdated(cellUnvalidated))
        // Even validated cellular must NOT displace unmetered validated Wi-Fi
        assertEquals(101L, tracker.onAvailableOrUpdated(cellValidated))
        // VPN network reported on default callback must be ignored
        assertEquals(101L, tracker.onDefaultNetworkChanged(vpnItself))
        // Losing Wi-Fi falls back cleanly to validated cellular
        assertEquals(202L, tracker.onLost(101L))
    }

    @Test
    fun `bidiWrapForLocale isolates LTR host, numeric IP-port, and RTL remarks appropriately`() {
        val raw = "DE-Frankfurt 10.2.3.4:443"
        val ipOnly = "10.2.3.4:443"
        val wrappedFa = bidiWrapForLocale(raw, Locale.forLanguageTag("fa"))
        val wrappedAr = bidiWrapForLocale(raw, Locale.forLanguageTag("ar"))
        val wrappedCkb = bidiWrapForLocale(raw, Locale.forLanguageTag("ckb"))
        val wrappedIpFa = bidiWrapForLocale(ipOnly, Locale.forLanguageTag("fa"))
        val wrappedEn = bidiWrapForLocale(raw, Locale.ENGLISH)
        val wrappedKmr = bidiWrapForLocale("سرور آلمان DE-1", Locale.forLanguageTag("kmr"))

        // Unicode directional isolates (LRI/RLI..PDI + context mark) wrap opposite-direction & numeric IP:port text
        assertTrue(wrappedFa != raw)
        assertTrue(wrappedAr != raw)
        assertTrue(wrappedCkb != raw)
        assertTrue(wrappedFa.contains(raw))
        assertTrue(wrappedIpFa.startsWith("\u2066") && wrappedIpFa.contains(ipOnly) && wrappedIpFa.endsWith("\u2069\u200F"))
        assertEquals(raw, wrappedEn)
        assertTrue(wrappedKmr.contains("سرور آلمان DE-1"))
        assertTrue(wrappedKmr != "سرور آلمان DE-1")
    }

    private fun sampleConfig(id: Long, remark: String, healthScore: Int) = ProxyConfig(
        id = id,
        normalizedHash = "hash_$id",
        protocol = ProxyProtocol.VLESS,
        server = "node$id.example.com",
        port = 443,
        credential = "uuid-$id",
        transport = TransportType.TCP,
        security = SecurityType.TLS,
        remark = remark,
        rawUri = "vless://uuid-$id@node$id.example.com:443#$remark",
        healthScore = healthScore
    )

    private class FakeCommandHost(
        var settings: UserSettings
    ) : VpnServiceCommandHost {
        val events = mutableListOf<String>()

        override fun cancelInFlightConnection() {
            events.add("cancel")
        }

        override suspend fun stopProxyCore() {
            events.add("stopCore")
        }

        override fun closeTun() {
            events.add("closeTun")
        }

        override suspend fun getSettings(): UserSettings = settings

        override fun ensureKillSwitchHoldTun(vpnConfig: VpnTunnelConfig) {
            events.add("holdKsTun")
        }

        override fun startTunnel(requestedConfigId: Long?, keepTunOnFailure: Boolean, sessionToken: Long?) {
            events.add("startTunnel:id=$requestedConfigId")
        }

        override suspend fun onServiceStopped(
            keepKillSwitch: Boolean,
            errorKind: ProxyCoreErrorKind?,
            detail: String?,
            lastConfig: ProxyConfig?,
            sessionToken: Long?
        ) {
            events.add("onServiceStopped:ks=$keepKillSwitch:tok=$sessionToken")
        }

        override suspend fun selectReplacementConfig(excludeId: Long?): ProxyConfig? = null

        override suspend fun requestSwitchTo(config: ProxyConfig, reason: SwitchReason) {
            events.add("switch:${config.id}")
        }

        override fun stopForegroundAndCancelNotification() {
            events.add("cancelNotif")
        }

        override fun stopServiceSelf() {
            events.add("stopSelf")
        }
    }

    private class FakeController : VpnServiceController {
        override fun isVpnPermissionGranted(): Boolean = true
        override fun preparePermissionIntent(): Intent? = null
        override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {}
        override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {}
    }

    private class InMemoryDao(initial: List<ProxyConfigEntity>) : ProxyConfigDao {
        private val items = Collections.synchronizedList(initial.toMutableList())
        override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
        override suspend fun getById(id: Long): ProxyConfigEntity? = items.firstOrNull { it.id == id }
        override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> =
            items.filter { it.isEnabled }.sortedByDescending { it.healthScore }
        override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> = items.filter { it.id in ids }
        override suspend fun getAllNormalizedHashes(): List<String> = items.map { it.normalizedHash }
        override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> = items.filter { it.isEnabled && it.lastTestedAtMs == null }
        override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> = emptyList()
        override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long = -1L
        override suspend fun update(config: ProxyConfigEntity) {}
        override suspend fun updateTestMetrics(
            id: Long, lastTestedAtMs: Long, lastLatencyMs: Int?,
            lastDownloadSpeedMbps: Double?, consecutiveFailures: Int,
            lastCountedFailureAtMs: Long?, healthScore: Int
        ) {}
        override suspend fun updateTestMetricsExtended(
            id: Long, lastTestedAtMs: Long, lastLatencyMs: Int?,
            lastDownloadSpeedMbps: Double?, lastUploadSpeedMbps: Double?,
            packetLossPercent: Double?, verificationStatus: VerificationStatus,
            consecutiveFailures: Int, lastCountedFailureAtMs: Long?, healthScore: Int
        ) {}
        override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
        override suspend fun updateRemark(id: Long, newRemark: String) {}
        override suspend fun setFavorite(id: Long, favorite: Boolean) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> = emptyList()
        override suspend fun deleteStaleUnfavorited(threshold: Int): Int = 0
    }
}

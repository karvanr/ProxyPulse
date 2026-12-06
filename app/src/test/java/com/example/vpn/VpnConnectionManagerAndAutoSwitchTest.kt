package com.example.vpn

import android.content.Intent
import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.DefaultVpnBypassSocketFactory
import com.example.core.proxy.FakeLibboxRuntime
import com.example.core.proxy.LibboxSetupOptions
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.proxy.SingBoxProxyCore
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class VpnConnectionManagerAndAutoSwitchTest {

    @Test
    fun `permission prepare flow transitions PERMISSION_REQUIRED then connects once granted`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = false)
        val tileUpdates = AtomicInteger(0)
        val node = sampleConfig(1L, "Alpha", healthScore = 92)
        val dao = InMemoryDao(listOf(node.toEntity()))
        var persistedRunning = false

        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = dao,
            serviceController = controller,
            settingsProvider = { UserSettings(killSwitchEnabled = true) },
            persistActiveSession = { _, running -> persistedRunning = running },
            tileStateUpdater = { tileUpdates.incrementAndGet() }
        )

        val firstAttempt = manager.connect(node)
        assertTrue(firstAttempt is VpnConnectActionResult.PermissionRequired)
        val errState = manager.vpnState.value as VpnState.Error
        assertEquals(VpnErrorReason.PERMISSION_REQUIRED, errState.reason)
        assertFalse(persistedRunning)

        val denied = manager.onVpnPermissionResult(false)
        assertTrue(denied is VpnConnectActionResult.Rejected)

        manager.connect(node)
        controller.permissionGranted = true
        val granted = manager.onVpnPermissionResult(true)
        assertTrue(granted is VpnConnectActionResult.Started)
        assertTrue(manager.vpnState.value is VpnState.Connecting)
        assertTrue(persistedRunning)
        assertEquals(1, controller.startedCommands.size)
        assertEquals(1L to false, controller.startedCommands.single().first to controller.startedCommands.single().second)

        val token = controller.startedCommands.single().third
        assertTrue(manager.onTunnelEstablished(node, killSwitchActive = true, sessionToken = token))
        val connected = manager.vpnState.value as VpnState.Connected
        assertEquals(1L, connected.config.id)
        assertTrue(connected.killSwitchActive)
        assertTrue(tileUpdates.get() >= 4)
    }

    @Test
    fun `unavailable native runtime rejects connect cleanly with CORE_UNAVAILABLE`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = false)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)
        val node = sampleConfig(1L, "Alpha", healthScore = 90)
        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = daoOf(node),
            serviceController = controller,
            settingsProvider = { UserSettings() },
            persistActiveSession = { _, _ -> }
        )

        val result = manager.connect(node)
        assertEquals(VpnConnectActionResult.Rejected(VpnErrorReason.CORE_UNAVAILABLE), result)
        val state = manager.vpnState.value as VpnState.Error
        assertEquals(VpnErrorReason.CORE_UNAVAILABLE, state.reason)
        assertTrue(controller.startedCommands.isEmpty())
    }

    @Test
    fun `requestDisconnect issues exactly one stopService and onServiceStopped never loops back`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)
        val node = sampleConfig(1L, "NodeA", healthScore = 90)
        var settings = UserSettings(killSwitchEnabled = false, activeConfigId = 1L, lastRequestedVpnRunning = false)

        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = daoOf(node),
            serviceController = controller,
            settingsProvider = { settings },
            persistActiveSession = { id, running ->
                settings = settings.copy(activeConfigId = id, lastRequestedVpnRunning = running)
            }
        )

        manager.connect(node)
        val token = controller.startedCommands.single().third
        manager.onTunnelEstablished(node, killSwitchActive = false, sessionToken = token)

        // UI / Tile disconnect requests stopService exactly once
        manager.requestDisconnect(userInitiated = true)
        assertEquals(1, controller.stopCommands.size)
        val disconnectToken = controller.stopCommands.single().second
        assertEquals(VpnState.Disconnected, manager.vpnState.value)

        // Service callback onServiceStopped MUST NOT call serviceController.stopService again
        assertTrue(manager.onServiceStopped(keepKillSwitch = false, sessionToken = disconnectToken))
        assertEquals(1, controller.stopCommands.size)
        assertFalse(settings.lastRequestedVpnRunning)
    }

    @Test
    fun `stale sessionToken callbacks cannot resurrect Connected after requestDisconnect`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)
        val nodeA = sampleConfig(1L, "NodeA", healthScore = 90)
        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = daoOf(nodeA),
            serviceController = controller,
            settingsProvider = { UserSettings() },
            persistActiveSession = { _, _ -> }
        )

        manager.connect(nodeA)
        val staleToken = controller.startedCommands.single().third

        // User disconnects before tunnel finishes establishing
        manager.requestDisconnect(userInitiated = true)
        assertEquals(VpnState.Disconnected, manager.vpnState.value)

        // Late onTunnelEstablished / onServiceStartFailed from cancelled session MUST be ignored
        assertFalse(manager.onTunnelEstablished(nodeA, killSwitchActive = false, sessionToken = staleToken))
        assertEquals(VpnState.Disconnected, manager.vpnState.value)
        assertFalse(
            manager.onServiceStartFailed(
                errorKind = null,
                detail = "late",
                lastConfig = nodeA,
                killSwitchHoldingTun = false,
                sessionToken = staleToken
            )
        )
        assertEquals(VpnState.Disconnected, manager.vpnState.value)
    }

    @Test
    fun `switching holds Kill Switch TUN, revoke and process death preserve sticky flag cleanly`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)
        val nodeA = sampleConfig(1L, "NodeA", healthScore = 90)
        val nodeB = sampleConfig(2L, "NodeB", healthScore = 95)
        var settings = UserSettings(killSwitchEnabled = true, activeConfigId = 1L, lastRequestedVpnRunning = true)

        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = InMemoryDao(listOf(nodeA.toEntity(), nodeB.toEntity())),
            serviceController = controller,
            settingsProvider = { settings },
            persistActiveSession = { id, running ->
                settings = settings.copy(activeConfigId = id, lastRequestedVpnRunning = running)
            }
        )

        manager.connect(nodeA)
        val tokenA = controller.startedCommands.last().third
        manager.onTunnelEstablished(nodeA, killSwitchActive = true, sessionToken = tokenA)

        manager.switchTo(nodeB, SwitchReason.MANUAL)
        val switching = manager.vpnState.value as VpnState.Switching
        assertEquals(1L, switching.fromConfig?.id)
        assertEquals(2L, switching.toConfig.id)
        assertTrue(switching.killSwitchHoldingTun)

        // Revocation always resets to Disconnected and clears persisted running flag
        manager.onServiceRevoked()
        assertEquals(VpnState.Disconnected, manager.vpnState.value)
        assertFalse(settings.lastRequestedVpnRunning)

        // Process death reconciliation resets in-memory Connecting state WITHOUT wiping
        // lastRequestedVpnRunning when OS sticky restart may still run
        manager.connect(nodeA)
        assertTrue(settings.lastRequestedVpnRunning)
        manager.reconcileAfterProcessDeath(serviceRunning = false, autoReconnectIfExpected = false)
        assertEquals(VpnState.Disconnected, manager.vpnState.value)
        assertTrue(settings.lastRequestedVpnRunning)
    }

    @Test
    fun `auto-switch enforces consecutive failure hysteresis, cooldown, and failed-node exclusion`() = runTest {
        var nowMs = 1_750_000_000_000L
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)

        val nodeA = sampleConfig(1L, "NodeA", healthScore = 70)
        val nodeB = sampleConfig(2L, "NodeB", healthScore = 92)
        val nodeC = sampleConfig(3L, "NodeC", healthScore = 88)
        val dao = InMemoryDao(listOf(nodeA.toEntity(), nodeB.toEntity(), nodeC.toEntity()))

        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = dao,
            serviceController = controller,
            settingsProvider = { UserSettings(autoSwitchEnabled = true, killSwitchEnabled = true) },
            persistActiveSession = { _, _ -> },
            clockMs = { nowMs }
        )

        val coordinator = AutoSwitchCoordinator(
            vpnConnectionManager = manager,
            configDao = dao,
            settingsProvider = { UserSettings(autoSwitchEnabled = true) },
            candidateVerifier = { true },
            clockMs = { nowMs }
        )

        manager.connect(nodeA)
        manager.onTunnelEstablished(nodeA, killSwitchActive = true)

        assertEquals(
            AutoSwitchDecision.WaitingForHysteresis(1, 3),
            coordinator.onActiveNodeObservation(success = false)
        )
        assertEquals(
            AutoSwitchDecision.WaitingForHysteresis(2, 3),
            coordinator.onActiveNodeObservation(success = false)
        )
        assertEquals(AutoSwitchDecision.Ignored, coordinator.onActiveNodeObservation(success = true))
        assertEquals(
            AutoSwitchDecision.WaitingForHysteresis(1, 3),
            coordinator.onActiveNodeObservation(success = false)
        )
        assertEquals(
            AutoSwitchDecision.WaitingForHysteresis(2, 3),
            coordinator.onActiveNodeObservation(success = false)
        )

        val switchedToB = coordinator.onActiveNodeObservation(success = false) as AutoSwitchDecision.Switched
        assertEquals(1L, switchedToB.from.id)
        assertEquals(2L, switchedToB.to.id)
        assertTrue(manager.vpnState.value is VpnState.Switching)
        manager.onTunnelEstablished(nodeB, killSwitchActive = true)

        nowMs += 30_000L
        coordinator.onActiveNodeObservation(success = false)
        coordinator.onActiveNodeObservation(success = false)
        val cooldownDecision = coordinator.onActiveNodeObservation(success = false)
        assertTrue(cooldownDecision is AutoSwitchDecision.CooldownActive)

        nowMs += AutoSwitchCoordinator.SWITCH_COOLDOWN_MS
        val switchedToC = coordinator.onActiveNodeObservation(success = false) as AutoSwitchDecision.Switched
        assertEquals(2L, switchedToC.from.id)
        assertEquals(3L, switchedToC.to.id)
    }

    @Test
    fun `auto-switch rejects below-margin candidate unless fresh fallback re-verification passes`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = buildCore(fakeRuntime)
        val controller = FakeVpnServiceController(permissionGranted = true)

        // Active node has 70; fallback node has 55 (does NOT satisfy 70 + 15 = 85 margin!)
        val active = sampleConfig(1L, "Active70", healthScore = 70)
        val fallback = sampleConfig(2L, "Fallback55", healthScore = 55)
        val dao = InMemoryDao(listOf(active.toEntity(), fallback.toEntity()))

        val manager = VpnConnectionManager(
            proxyCore = core,
            configDao = dao,
            serviceController = controller,
            settingsProvider = { UserSettings(autoSwitchEnabled = true) },
            persistActiveSession = { _, _ -> }
        )
        manager.connect(active)
        manager.onTunnelEstablished(active, killSwitchActive = false)

        // Case 1: fresh re-verification fails -> MUST NOT switch
        var verifyResult = false
        val coordinator = AutoSwitchCoordinator(
            vpnConnectionManager = manager,
            configDao = dao,
            settingsProvider = { UserSettings(autoSwitchEnabled = true) },
            candidateVerifier = { verifyResult }
        )

        repeat(2) { coordinator.onActiveNodeObservation(success = false) }
        val rejected = coordinator.onActiveNodeObservation(success = false)
        assertEquals(AutoSwitchDecision.NoBetterCandidate, rejected)
        assertTrue(manager.vpnState.value is VpnState.Connected)

        // Case 2: fresh re-verification passes on non-excluded fallback -> switches cleanly
        val coordinator2 = AutoSwitchCoordinator(
            vpnConnectionManager = manager,
            configDao = dao,
            settingsProvider = { UserSettings(autoSwitchEnabled = true) },
            candidateVerifier = { true }
        )
        repeat(2) { coordinator2.onActiveNodeObservation(success = false) }
        val switched = coordinator2.onActiveNodeObservation(success = false)
        assertTrue(switched is AutoSwitchDecision.Switched)
        assertEquals(2L, (switched as AutoSwitchDecision.Switched).to.id)
    }

    private fun buildCore(fakeRuntime: FakeLibboxRuntime) = SingBoxProxyCore(
        libboxRuntime = fakeRuntime,
        configBuilder = SingBoxConfigBuilder(),
        vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
        setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") }
    )

    private fun daoOf(vararg configs: ProxyConfig) = InMemoryDao(configs.map { it.toEntity() })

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

    private class FakeVpnServiceController(
        var permissionGranted: Boolean
    ) : VpnServiceController {
        val startedCommands = mutableListOf<Triple<Long, Boolean, Long>>()
        val stopCommands = mutableListOf<Pair<Boolean, Long>>()

        override fun isVpnPermissionGranted(): Boolean = permissionGranted
        override fun preparePermissionIntent(): Intent? = if (permissionGranted) null else Intent("FAKE_PREPARE")
        override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {
            startedCommands.add(Triple(configId, isSwitch, sessionToken))
        }
        override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {
            stopCommands.add(keepKillSwitchTun to sessionToken)
        }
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
            id: Long,
            lastTestedAtMs: Long,
            lastLatencyMs: Int?,
            lastDownloadSpeedMbps: Double?,
            consecutiveFailures: Int,
            lastCountedFailureAtMs: Long?,
            healthScore: Int
        ) {}
        override suspend fun updateTestMetricsExtended(
            id: Long,
            lastTestedAtMs: Long,
            lastLatencyMs: Int?,
            lastDownloadSpeedMbps: Double?,
            lastUploadSpeedMbps: Double?,
            packetLossPercent: Double?,
            verificationStatus: VerificationStatus,
            consecutiveFailures: Int,
            lastCountedFailureAtMs: Long?,
            healthScore: Int
        ) {}
        override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
        override suspend fun updateRemark(id: Long, newRemark: String) {}
        override suspend fun setFavorite(id: Long, favorite: Boolean) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> =
            emptyList()
        override suspend fun deleteStaleUnfavorited(threshold: Int): Int = 0
    }
}

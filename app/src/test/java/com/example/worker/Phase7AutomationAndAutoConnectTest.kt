package com.example.worker

import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.collector.CollectionOrchestrator
import com.example.data.collector.HttpFetchResponse
import com.example.data.collector.HttpFetchResult
import com.example.data.collector.HttpFetcher
import com.example.data.collector.SubscriptionCollector
import com.example.data.collector.TelegramChannelCollector
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.data.testing.BaselineChecker
import com.example.data.testing.BaselineStatus
import com.example.data.testing.HttpProbeAttemptResult
import com.example.data.testing.LocalPortAllocator
import com.example.data.testing.ProxiedHttpProbeTransport
import com.example.data.testing.SpeedProbeAttemptResult
import com.example.data.testing.Stage1FastFilter
import com.example.data.testing.Stage1NetworkProber
import com.example.data.testing.Stage1ProbeOutcome
import com.example.data.testing.Stage2And3ProbeRunner
import com.example.data.testing.TestingEngine
import com.example.domain.collector.CollectionError
import com.example.domain.collector.NoOpIpCountryResolver
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SourceType
import com.example.domain.model.TransportType
import com.example.domain.model.SecurityType
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.BestServerScorer
import com.example.testing.FakeTestResultDaoBase
import com.example.testing.InMemoryTombstoneDao
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnServiceController
import com.example.vpn.VpnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class Phase7AutomationAndAutoConnectTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `BestServerScorer ranks verified fast nodes first and excludes ineligible entries`() {
        val now = 1_750_000_000_000L
        val settings = UserSettings(
            minAcceptableQuality = 40,
            maxTestResultAgeHours = 24,
            preferredProtocol = ProxyProtocol.VLESS,
            preferredCountries = setOf("DE"),
            excludedCountries = setOf("RU")
        )

        val candidates = listOf(
            // Eligible winner: DE + VLESS + low latency + high throughput
            verifiedConfig(1L, "Winner-DE", ProxyProtocol.VLESS, "DE", 65, 38.0, 14.0, 0.0, 92, now - 60_000L),
            // Eligible slower node
            verifiedConfig(2L, "Second-FI", ProxyProtocol.TROJAN, "FI", 240, 12.0, 4.0, 5.0, 76, now - 60_000L),
            // Excluded: country in excludedCountries
            verifiedConfig(3L, "Excluded-RU", ProxyProtocol.VLESS, "RU", 30, 50.0, 20.0, 0.0, 99, now - 60_000L),
            // Excluded: stale result (> 24h old)
            verifiedConfig(4L, "Stale-DE", ProxyProtocol.VLESS, "DE", 40, 45.0, 15.0, 0.0, 95, now - 30L * 3_600_000L),
            // Excluded: TCP-only REACHABLE without Stage 2 verification
            verifiedConfig(5L, "ReachableOnly", ProxyProtocol.VLESS, "DE", 40, null, null, null, 0, now - 1_000L)
                .copy(verificationStatus = VerificationStatus.REACHABLE),
            // Excluded: SSR incompatible with sing-box
            verifiedConfig(6L, "Incompatible-SSR", ProxyProtocol.SHADOWSOCKSR, "DE", 40, 40.0, 10.0, 0.0, 90, now - 1_000L),
            // Excluded: consecutive failures > 0
            verifiedConfig(7L, "Failing", ProxyProtocol.VLESS, "DE", 50, 30.0, 10.0, 0.0, 50, now - 1_000L)
                .copy(consecutiveFailures = 1)
        )

        val ranked = BestServerScorer.rankCandidates(candidates, settings, now)
        assertEquals(listOf(1L, 2L), ranked.map { it.config.id })
        assertTrue(ranked[0].compositeScore > ranked[1].compositeScore)
        assertEquals(12, ranked[0].preferredMatchBonus)
    }

    @Test
    fun `StartupAutomationCoordinator triggers once per session, tolerates partial source failures, waits offline, and falls back to 2nd server`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            tempFolder.newFile("startup_prefs.preferences_pb")
        }
        val prefs = UserPreferencesRepository(dataStore, 4)
        prefs.setBuiltInSourcesSeeded(true)
        prefs.setAutoConnectConsentAccepted(true)
        prefs.setAutomationPreferences(
            autoSyncOnLaunch = true,
            autoTestNewOnLaunch = true,
            autoTestUntestedOnNextSync = false,
            syncNotificationsEnabled = false,
            syncRetryOnNetworkReturn = true
        )

        val sourceDao = SimpleSourceDao(
            listOf(
                ConfigSourceEntity(
                    id = 1L,
                    name = "Working Feed",
                    type = SourceType.RAW_URL,
                    location = "https://example.com/ok.txt",
                    isEnabled = true,
                    createdAtMs = 1L
                ),
                ConfigSourceEntity(
                    id = 2L,
                    name = "Failing Feed",
                    type = SourceType.RAW_URL,
                    location = "https://example.com/fail.txt",
                    isEnabled = true,
                    createdAtMs = 2L
                )
            )
        )
        val configDao = SimpleProxyConfigDao()
        val resultDao = FakeTestResultDaoBase()
        val tombstoneDao = InMemoryTombstoneDao()
        val sourceRepo = SourceRepository(sourceDao, prefs)
        val proxyRepo = ProxyRepository(configDao, sourceDao, resultDao, tombstoneDao)

        val fetchCalls = AtomicInteger(0)
        val fetcher = object : HttpFetcher {
            override suspend fun fetchText(
                url: String,
                headers: Map<String, String>,
                maxBytes: Long
            ): HttpFetchResult {
                fetchCalls.incrementAndGet()
                return if (url.endsWith("/ok.txt")) {
                    HttpFetchResult.Success(
                        HttpFetchResponse(
                            statusCode = 200,
                            headers = emptyMap(),
                            body = """
                                vless://11111111-1111-1111-1111-111111111111@198.51.100.10:443?type=tcp&security=tls#Cand1
                                vless://22222222-2222-2222-2222-222222222222@198.51.100.11:443?type=tcp&security=tls#Cand2
                            """.trimIndent(),
                            finalUrl = url
                        )
                    )
                } else {
                    HttpFetchResult.Failure(CollectionError.HttpStatus(503))
                }
            }
        }
        val orchestrator = CollectionOrchestrator(
            sourceRepository = sourceRepo,
            proxyRepository = proxyRepo,
            telegramCollector = TelegramChannelCollector(fetcher) { prefs.getTelegramMirrorBaseUrl() },
            subscriptionCollector = SubscriptionCollector(fetcher),
            ipCountryResolver = NoOpIpCountryResolver
        )
        val fakeCore = object : ProxyCore {
            override val coreName = "sing-box 1.14.7"
            override fun isCoreBinaryAvailable() = true
            override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int) =
                Result.success(LocalProxyHandle("h-${config.id}", "127.0.0.1", socksPort))
            override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
            override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                Result.success(Unit)
            override suspend fun stopVpn() {}
            override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
        }
        val testingEngine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = tombstoneDao,
            baselineChecker = object : BaselineChecker {
                override suspend fun check(requireCore: Boolean) = BaselineStatus(true, true)
            },
            stage1FastFilter = Stage1FastFilter(
                prober = object : Stage1NetworkProber {
                    override suspend fun resolveDns(host: String, timeoutMs: Int) =
                        listOf(InetAddress.getByName("127.0.0.1"))

                    override suspend fun connectTcpAndOptionalTls(
                        addresses: List<InetAddress>,
                        port: Int,
                        timeoutMs: Int,
                        performTlsHandshake: Boolean,
                        sniHost: String?,
                        allowInsecure: Boolean
                    ) = Stage1ProbeOutcome(true, 10)
                }
            ),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = fakeCore,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                        return if (handle.instanceId == "h-1") {
                            HttpProbeAttemptResult.Success(45)
                        } else {
                            HttpProbeAttemptResult.Success(110)
                        }
                    }

                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        if (handle.instanceId == "h-1") SpeedProbeAttemptResult.Success(40.0) else SpeedProbeAttemptResult.Success(20.0)

                    override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int) =
                        SpeedProbeAttemptResult.Success(12.0)
                }
            ),
            settingsProvider = { prefs.getCurrentSettings() },
            isLowRamProvider = { false }
        )

        lateinit var vpnManager: VpnConnectionManager
        val attemptedIds = mutableListOf<Long>()
        val controller = object : VpnServiceController {
            override fun isVpnPermissionGranted() = true
            override fun preparePermissionIntent(): Intent? = null
            override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {
                attemptedIds.add(configId)
                if (attemptedIds.size == 1) {
                    vpnManager.onServiceStartFailed(
                        errorKind = ProxyCoreErrorKind.CORE_RUNTIME,
                        detail = "Simulated first candidate failure",
                        lastConfig = null,
                        killSwitchHoldingTun = false,
                        sessionToken = sessionToken
                    )
                } else {
                    vpnManager.onTunnelEstablished(
                        config = verifiedConfig(configId, "Cand2", ProxyProtocol.VLESS, "DE", 110, 20.0, 12.0, 0.0, 80, System.currentTimeMillis()),
                        killSwitchActive = false,
                        sessionToken = sessionToken
                    )
                }
            }
            override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {}
        }
        vpnManager = VpnConnectionManager(
            proxyCore = fakeCore,
            configDao = configDao,
            serviceController = controller,
            settingsProvider = { prefs.getCurrentSettings() },
            persistActiveSession = { id, running -> prefs.setActiveVpnSession(id, running) }
        )

        val baselineChecks = AtomicInteger(0)
        val coordinator = StartupAutomationCoordinator(
            sourceRepository = sourceRepo,
            collectionOrchestrator = orchestrator,
            proxyRepository = proxyRepo,
            testingEngine = testingEngine,
            baselineChecker = object : BaselineChecker {
                override suspend fun check(requireCore: Boolean) =
                    BaselineStatus(networkPassed = baselineChecks.incrementAndGet() > 1, coreAvailable = true)
            },
            userPreferencesRepository = prefs,
            vpnConnectionManager = vpnManager,
            networkReturnObserver = NetworkReturnObserver { true }
        )

        // Repeated startIfNeeded() must trigger only ONCE
        coordinator.executePipeline(forceSyncEvenIfDisabled = false)
        assertEquals(2, fetchCalls.get())

        val st = coordinator.state.value
        assertTrue("Expected PartiallyCompleted, got ${st.syncPhase}", st.syncPhase is StartupSyncPhase.PartiallyCompleted)
        val syncDone = st.syncPhase as StartupSyncPhase.PartiallyCompleted
        assertEquals(1, syncDone.succeededSources)
        assertEquals(1, syncDone.failedSources)
        assertEquals(2, syncDone.newlyAddedConfigs)

        assertTrue("Expected Connected autoConnectPhase, got ${st.autoConnectPhase}", st.autoConnectPhase is AutoConnectPhase.Connected)
        assertEquals(2, attemptedIds.size)
        assertTrue(vpnManager.vpnState.value is VpnState.Connected)

        // Subsequent startIfNeeded does nothing (hasTriggeredSession guard)
        coordinator.startIfNeeded()
        coordinator.startIfNeeded()
        delay(50L)
        assertEquals(2, fetchCalls.get())
    }

    @Test
    fun `autoConnect requires consent before connecting and respects user disconnect in session`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            tempFolder.newFile("consent_prefs.preferences_pb")
        }
        val prefs = UserPreferencesRepository(dataStore, 4)
        prefs.setAutoConnectConsentAccepted(false)

        val configDao = SimpleProxyConfigDao(
            listOf(
                verifiedConfig(1L, "Ready-DE", ProxyProtocol.VLESS, "DE", 60, 25.0, 10.0, 0.0, 90, System.currentTimeMillis()).toEntity()
            )
        )
        val fakeCore = object : ProxyCore {
            override val coreName = "sing-box 1.14.7"
            override fun isCoreBinaryAvailable() = true
            override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int) =
                Result.failure<LocalProxyHandle>(IllegalStateException())
            override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
            override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                Result.success(Unit)
            override suspend fun stopVpn() {}
            override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
        }
        val vpnManager = VpnConnectionManager(
            proxyCore = fakeCore,
            configDao = configDao,
            serviceController = object : VpnServiceController {
                override fun isVpnPermissionGranted() = true
                override fun preparePermissionIntent(): Intent? = null
                override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {}
                override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {}
            },
            settingsProvider = { prefs.getCurrentSettings() },
            persistActiveSession = { _, _ -> }
        )
        val sourceDao = SimpleSourceDao(emptyList())
        val sourceRepo = SourceRepository(sourceDao, prefs)
        val proxyRepo = ProxyRepository(configDao, sourceDao, FakeTestResultDaoBase(), InMemoryTombstoneDao())
        val emptyFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long) =
                HttpFetchResult.Failure(CollectionError.EmptyPayload)
        }
        val coordinator = StartupAutomationCoordinator(
            sourceRepository = sourceRepo,
            collectionOrchestrator = CollectionOrchestrator(
                sourceRepo,
                proxyRepo,
                TelegramChannelCollector(emptyFetcher) { "" },
                SubscriptionCollector(emptyFetcher),
                NoOpIpCountryResolver
            ),
            proxyRepository = proxyRepo,
            testingEngine = TestingEngine(
                configDao, FakeTestResultDaoBase(), InMemoryTombstoneDao(),
                object : BaselineChecker {
                    override suspend fun check(requireCore: Boolean) = BaselineStatus(true, true)
                },
                Stage1FastFilter(prober = object : Stage1NetworkProber {
                    override suspend fun resolveDns(host: String, timeoutMs: Int) = emptyList<InetAddress>()
                    override suspend fun connectTcpAndOptionalTls(
                        addresses: List<InetAddress>,
                        port: Int,
                        timeoutMs: Int,
                        performTlsHandshake: Boolean,
                        sniHost: String?,
                        allowInsecure: Boolean
                    ) = Stage1ProbeOutcome(false, null)
                }),
                Stage2And3ProbeRunner(fakeCore, LocalPortAllocator(), object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                        HttpProbeAttemptResult.Success(10)
                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(10.0)
                }),
                { prefs.getCurrentSettings() },
                { false }
            ),
            baselineChecker = object : BaselineChecker {
                override suspend fun check(requireCore: Boolean) = BaselineStatus(true, true)
            },
            userPreferencesRepository = prefs,
            vpnConnectionManager = vpnManager,
            networkReturnObserver = NetworkReturnObserver { true }
        )

        coordinator.runAutoConnectFlow(prefs.getCurrentSettings())
        assertEquals(AutoConnectPhase.NeedsConsent, coordinator.state.value.autoConnectPhase)

        // User explicitly disconnects -> auto-connect must skip
        vpnManager.requestDisconnect()
        prefs.setAutoConnectConsentAccepted(true)
        coordinator.runAutoConnectFlow(prefs.getCurrentSettings())
        assertTrue(coordinator.state.value.autoConnectPhase is AutoConnectPhase.Skipped)
    }

    private fun verifiedConfig(
        id: Long,
        remark: String,
        protocol: ProxyProtocol,
        country: String,
        latencyMs: Int,
        downMbps: Double?,
        upMbps: Double?,
        lossPct: Double?,
        healthScore: Int,
        testedAtMs: Long
    ) = ProxyConfig(
        id = id,
        normalizedHash = "h_$id",
        protocol = protocol,
        server = "198.51.100.$id",
        port = 443,
        credential = "cred-$id",
        transport = TransportType.TCP,
        security = SecurityType.TLS,
        remark = remark,
        countryCode = country,
        hostCountryCode = country,
        rawUri = "${protocol.scheme}://cred-$id@198.51.100.$id:443#$remark",
        lastTestedAtMs = testedAtMs,
        lastLatencyMs = latencyMs,
        lastDownloadSpeedMbps = downMbps,
        lastUploadSpeedMbps = upMbps,
        packetLossPercent = lossPct,
        verificationStatus = if (downMbps != null) VerificationStatus.FULLY_TESTED else VerificationStatus.PROTOCOL_VALID,
        healthScore = healthScore,
        isEnabled = true
    )

    private class SimpleSourceDao(initial: List<ConfigSourceEntity>) : ConfigSourceDao {
        private val items = Collections.synchronizedList(initial.toMutableList())
        override fun observeAllSources(): Flow<List<ConfigSourceEntity>> = emptyFlow()
        override suspend fun getEnabledSources() = synchronized(items) { items.filter { it.isEnabled } }
        override suspend fun getAllSources() = synchronized(items) { items.toList() }
        override suspend fun getById(id: Long) = synchronized(items) { items.firstOrNull { it.id == id } }
        override suspend fun getByLocation(location: String) = synchronized(items) { items.firstOrNull { it.location == location } }
        override suspend fun insertIgnore(source: ConfigSourceEntity): Long = -1L
        override suspend fun update(source: ConfigSourceEntity) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun updateSourceStats(id: Long, lastUpdatedAtMs: Long, lastFoundCount: Int, lastError: String?) {}
        override suspend fun updateSourceDetails(id: Long, name: String, location: String, telegramMaxPages: Int, telegramRecentLimit: Int) {}
        override suspend fun markBuiltInMetadata(location: String, isBuiltIn: Boolean, builtInGroup: String?) {}
        override suspend fun deleteById(id: Long) {}
    }

    private class SimpleProxyConfigDao(initial: List<ProxyConfigEntity> = emptyList()) : ProxyConfigDao {
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val items = Collections.synchronizedList(initial.toMutableList())
        private val flow = MutableStateFlow<List<ProxyConfigEntity>>(initial.toList())
        private fun emit() { flow.value = synchronized(items) { items.toList() } }

        override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = flow
        override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
        override suspend fun getById(id: Long) = synchronized(items) { items.firstOrNull { it.id == id } }
        override suspend fun getEnabledOrderedByBest() = synchronized(items) { items.filter { it.isEnabled } }
        override suspend fun getByIds(ids: List<Long>) = synchronized(items) { items.filter { it.id in ids } }
        override suspend fun getAllNormalizedHashes() = synchronized(items) { items.map { it.normalizedHash } }
        override suspend fun getUntestedEnabled() = synchronized(items) { items.filter { it.isEnabled && it.lastTestedAtMs == null } }
        override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> = synchronized(items) {
            configs.map { entity ->
                if (items.any { it.normalizedHash == entity.normalizedHash }) -1L
                else {
                    val saved = entity.copy(id = nextId++)
                    items.add(saved)
                    saved.id
                }
            }
        }.also { emit() }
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
        ) {
            synchronized(items) {
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    items[idx] = items[idx].copy(
                        lastTestedAtMs = lastTestedAtMs,
                        lastLatencyMs = lastLatencyMs,
                        lastDownloadSpeedMbps = lastDownloadSpeedMbps,
                        lastUploadSpeedMbps = lastUploadSpeedMbps,
                        packetLossPercent = packetLossPercent,
                        verificationStatus = verificationStatus,
                        consecutiveFailures = consecutiveFailures,
                        lastCountedFailureAtMs = lastCountedFailureAtMs,
                        healthScore = healthScore
                    )
                }
            }
            emit()
        }
        override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
        override suspend fun updateRemark(id: Long, newRemark: String) {}
        override suspend fun setFavorite(id: Long, favorite: Boolean) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int) = emptyList<ProxyConfigEntity>()
        override suspend fun deleteStaleUnfavorited(threshold: Int) = 0
    }
}

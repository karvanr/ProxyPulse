package com.example.worker

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.collector.CollectionOrchestrator
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.data.testing.BaselineChecker
import com.example.data.testing.TestingEngine
import com.example.domain.model.ProxyConfig
import com.example.domain.testing.BestServerScorer
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunOptions
import com.example.vpn.VpnConnectActionResult
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

sealed interface StartupSyncPhase {
    data object Idle : StartupSyncPhase
    data object Preparing : StartupSyncPhase
    data object CheckingConnection : StartupSyncPhase
    data object WaitingForNetwork : StartupSyncPhase
    data class SynchronizingSources(
        val completed: Int,
        val total: Int,
        val currentSourceName: String
    ) : StartupSyncPhase

    data class Completed(
        val newlyAddedConfigs: Int,
        val telegramProxiesAdded: Int,
        val duplicates: Int,
        val durationMs: Long
    ) : StartupSyncPhase

    data class PartiallyCompleted(
        val succeededSources: Int,
        val failedSources: Int,
        val newlyAddedConfigs: Int,
        val telegramProxiesAdded: Int,
        val duplicates: Int,
        val durationMs: Long
    ) : StartupSyncPhase

    data class Failed(val message: String) : StartupSyncPhase
}

sealed interface StartupTestPhase {
    data object Idle : StartupTestPhase
    data class Queued(val totalCount: Int) : StartupTestPhase
    data object Running : StartupTestPhase
    data class Completed(val passedCount: Int, val failedCount: Int) : StartupTestPhase
    data class Skipped(val reason: String) : StartupTestPhase
}

sealed interface AutoConnectPhase {
    data object Idle : AutoConnectPhase
    data object NeedsConsent : AutoConnectPhase
    data class NeedsVpnPermission(val candidate: ProxyConfig) : AutoConnectPhase
    data object SelectingBest : AutoConnectPhase
    data class TryingCandidate(
        val configRemark: String,
        val attempt: Int,
        val maxAttempts: Int,
        val score: Int
    ) : AutoConnectPhase

    data class Connected(
        val configRemark: String,
        val score: Int,
        val reasonSummary: String
    ) : AutoConnectPhase

    data class Skipped(val reason: String) : AutoConnectPhase
    data class Failed(val reason: String) : AutoConnectPhase
}

data class StartupAutomationState(
    val syncPhase: StartupSyncPhase = StartupSyncPhase.Idle,
    val testPhase: StartupTestPhase = StartupTestPhase.Idle,
    val autoConnectPhase: AutoConnectPhase = AutoConnectPhase.Idle,
    val bannerDismissed: Boolean = false
) {
    val isBusy: Boolean
        get() = syncPhase is StartupSyncPhase.Preparing ||
            syncPhase is StartupSyncPhase.CheckingConnection ||
            syncPhase is StartupSyncPhase.WaitingForNetwork ||
            syncPhase is StartupSyncPhase.SynchronizingSources ||
            testPhase is StartupTestPhase.Queued ||
            testPhase is StartupTestPhase.Running ||
            autoConnectPhase is AutoConnectPhase.SelectingBest ||
            autoConnectPhase is AutoConnectPhase.TryingCandidate
}

fun interface NetworkReturnObserver {
    suspend fun awaitNetworkAvailable(): Boolean
}

@Singleton
class AndroidNetworkReturnObserver @Inject constructor(
    @ApplicationContext private val context: Context
) : NetworkReturnObserver {

    @SuppressLint("MissingPermission")
    override suspend fun awaitNetworkAvailable(): Boolean = suspendCancellableCoroutine { cont ->
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            if (cont.isActive) cont.resume(false)
            return@suspendCancellableCoroutine
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val valid = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                if (valid && cont.isActive) {
                    runCatching { cm.unregisterNetworkCallback(this) }
                    cont.resume(true)
                }
            }

            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps != null &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    cont.isActive
                ) {
                    runCatching { cm.unregisterNetworkCallback(this) }
                    cont.resume(true)
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val registered = runCatching { cm.registerNetworkCallback(request, callback) }.isSuccess
        if (!registered && cont.isActive) {
            cont.resume(false)
            return@suspendCancellableCoroutine
        }
        cont.invokeOnCancellation {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
}

/**
 * Coordinates automatic startup source synchronization, immediate newly-imported/untested config
 * verification, and automatic best-server VPN connection ONCE per app session.
 *
 * Protected by [hasTriggeredSession] so Compose recompositions, configuration changes, and tab
 * switches NEVER re-trigger startup sync or interrupt active sessions.
 */
@Singleton
class StartupAutomationCoordinator(
    private val sourceRepository: SourceRepository,
    private val collectionOrchestrator: CollectionOrchestrator,
    private val proxyRepository: ProxyRepository,
    private val testingEngine: TestingEngine,
    private val baselineChecker: BaselineChecker,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val vpnConnectionManager: VpnConnectionManager,
    private val networkReturnObserver: NetworkReturnObserver,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val syncNotificationPoster: ((newlyAdded: Int, failed: Int) -> Unit)? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        sourceRepository: SourceRepository,
        collectionOrchestrator: CollectionOrchestrator,
        proxyRepository: ProxyRepository,
        testingEngine: TestingEngine,
        baselineChecker: BaselineChecker,
        userPreferencesRepository: UserPreferencesRepository,
        vpnConnectionManager: VpnConnectionManager,
        networkReturnObserver: AndroidNetworkReturnObserver
    ) : this(
        sourceRepository = sourceRepository,
        collectionOrchestrator = collectionOrchestrator,
        proxyRepository = proxyRepository,
        testingEngine = testingEngine,
        baselineChecker = baselineChecker,
        userPreferencesRepository = userPreferencesRepository,
        vpnConnectionManager = vpnConnectionManager,
        networkReturnObserver = networkReturnObserver as NetworkReturnObserver,
        syncNotificationPoster = { newlyAdded, failed ->
            postSyncNotificationIfAllowed(context, newlyAdded, failed)
        }
    )

    private val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hasTriggeredSession = AtomicBoolean(false)
    private val pipelineMutex = Mutex()
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(StartupAutomationState())
    val state: StateFlow<StartupAutomationState> = _state.asStateFlow()

    /**
     * Runs startup synchronization + auto-test + auto-connect at most once per app process session.
     * Safe to invoke from Application.onCreate() or Dashboard composition without duplicating work.
     */
    fun startIfNeeded() {
        if (!hasTriggeredSession.compareAndSet(false, true)) return
        launchPipeline(forceSyncEvenIfDisabled = false)
    }

    /** Explicit retry or manual Refresh Startup trigger from Dashboard banner. */
    fun retryStartupSyncNow() {
        hasTriggeredSession.set(true)
        activeJob?.cancel()
        launchPipeline(forceSyncEvenIfDisabled = true)
    }

    fun dismissBanner() {
        _state.update { it.copy(bannerDismissed = true) }
    }

    fun acceptAutoConnectConsent() {
        coordinatorScope.launch {
            userPreferencesRepository.setAutoConnectConsentAccepted(true)
            runAutoConnectFlow(userPreferencesRepository.getCurrentSettings())
        }
    }

    fun declineAutoConnectConsent() {
        coordinatorScope.launch {
            userPreferencesRepository.setAutoConnectConsentAccepted(false)
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Skipped("Auto-connect declined by user"))
            }
        }
    }

    fun resumeAutoConnectAfterPermission() {
        coordinatorScope.launch {
            val settings = userPreferencesRepository.getCurrentSettings()
            runAutoConnectFlow(settings)
        }
    }

    fun triggerAutoSelectAndConnectNow() {
        coordinatorScope.launch {
            val settings = userPreferencesRepository.getCurrentSettings()
            if (!settings.autoConnectConsentAccepted) {
                _state.update { it.copy(autoConnectPhase = AutoConnectPhase.NeedsConsent) }
                return@launch
            }
            runAutoConnectFlow(settings, ignoreDisabledAutoAfterStartup = true)
        }
    }

    private fun launchPipeline(forceSyncEvenIfDisabled: Boolean) {
        activeJob = coordinatorScope.launch {
            pipelineMutex.withLock {
                executePipeline(forceSyncEvenIfDisabled)
            }
        }
    }

    internal suspend fun executePipeline(forceSyncEvenIfDisabled: Boolean = false) {
        val startedMs = clockMs()
        try {
            _state.update {
                it.copy(
                    syncPhase = StartupSyncPhase.Preparing,
                    bannerDismissed = false
                )
            }
            sourceRepository.initializeBuiltInSources()
            val settings = userPreferencesRepository.getCurrentSettings()

            var newConfigIds = emptyList<Long>()
            if (settings.autoSyncOnLaunch || forceSyncEvenIfDisabled) {
                _state.update { it.copy(syncPhase = StartupSyncPhase.CheckingConnection) }
                val baseline = baselineChecker.check(requireCore = false)
                if (!baseline.networkPassed) {
                    if (settings.syncRetryOnNetworkReturn) {
                        _state.update { it.copy(syncPhase = StartupSyncPhase.WaitingForNetwork) }
                        val restored = networkReturnObserver.awaitNetworkAvailable()
                        if (!restored) {
                            _state.update {
                                it.copy(syncPhase = StartupSyncPhase.Failed("Offline"))
                            }
                            return
                        }
                    } else {
                        _state.update {
                            it.copy(syncPhase = StartupSyncPhase.Failed("Offline"))
                        }
                        return
                    }
                }

                val enabledSources = sourceRepository.getEnabledSources()
                if (enabledSources.isEmpty()) {
                    _state.update {
                        it.copy(
                            syncPhase = StartupSyncPhase.Completed(
                                newlyAddedConfigs = 0,
                                telegramProxiesAdded = 0,
                                duplicates = 0,
                                durationMs = 0L
                            )
                        )
                    }
                } else {
                    val addedIds = LinkedHashSet<Long>()
                    var totalAdded = 0
                    var totalTelegram = 0
                    var totalDupes = 0
                    var succeeded = 0
                    var failed = 0

                    enabledSources.forEachIndexed { index, source ->
                        _state.update {
                            it.copy(
                                syncPhase = StartupSyncPhase.SynchronizingSources(
                                    completed = index,
                                    total = enabledSources.size,
                                    currentSourceName = source.name
                                )
                            )
                        }
                        val report = try {
                            collectionOrchestrator.collectSingleSource(source)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        if (report != null && report.isSuccess) {
                            succeeded++
                            totalAdded += report.newlyAddedCount
                            totalTelegram += report.telegramProxiesAddedCount
                            totalDupes += report.duplicateCount
                            addedIds.addAll(report.newlyAddedConfigIds)
                        } else {
                            failed++
                        }
                    }

                    newConfigIds = addedIds.toList()
                    val elapsed = (clockMs() - startedMs).coerceAtLeast(0L)
                    val finalSyncPhase = when {
                        succeeded == 0 && failed > 0 ->
                            StartupSyncPhase.Failed("All $failed sources failed")
                        failed > 0 ->
                            StartupSyncPhase.PartiallyCompleted(
                                succeededSources = succeeded,
                                failedSources = failed,
                                newlyAddedConfigs = totalAdded,
                                telegramProxiesAdded = totalTelegram,
                                duplicates = totalDupes,
                                durationMs = elapsed
                            )
                        else ->
                            StartupSyncPhase.Completed(
                                newlyAddedConfigs = totalAdded,
                                telegramProxiesAdded = totalTelegram,
                                duplicates = totalDupes,
                                durationMs = elapsed
                            )
                    }
                    _state.update { it.copy(syncPhase = finalSyncPhase) }
                    if (settings.syncNotificationsEnabled) {
                        runCatching { syncNotificationPoster?.invoke(totalAdded, failed) }
                    }
                }
            } else {
                _state.update { it.copy(syncPhase = StartupSyncPhase.Idle) }
            }

            // Task 4: Automatic Testing of newly added (+ untested backlog on first migration) configs
            if (settings.autoTestNewOnLaunch) {
                val untestedIds = if (settings.autoTestUntestedOnNextSync) {
                    proxyRepository.getUntestedCompatibleIds(settings).also {
                        userPreferencesRepository.markUntestedBacklogConsumed()
                    }
                } else {
                    emptyList()
                }
                val candidateIds = (newConfigIds + untestedIds).distinct()
                if (candidateIds.isEmpty()) {
                    _state.update {
                        it.copy(testPhase = StartupTestPhase.Skipped("No new configs to test"))
                    }
                } else if (vpnConnectionManager.isTunnelActiveOrConnecting()) {
                    _state.update {
                        it.copy(testPhase = StartupTestPhase.Skipped("VPN tunnel active"))
                    }
                } else {
                    _state.update { it.copy(testPhase = StartupTestPhase.Queued(candidateIds.size)) }
                    runAutoTesting(candidateIds, settings)
                }
            } else {
                _state.update {
                    it.copy(testPhase = StartupTestPhase.Skipped("Auto-test disabled"))
                }
            }

            // Task 15: Automatic Connection to Best Server
            val latestSettings = userPreferencesRepository.getCurrentSettings()
            runAutoConnectFlow(latestSettings)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    syncPhase = StartupSyncPhase.Failed(t.message ?: "Startup sync error")
                )
            }
        }
    }

    private suspend fun runAutoTesting(candidateIds: List<Long>, settings: UserSettings) {
        val cappedIds = candidateIds.take(MAX_STARTUP_AUTO_TEST_CONFIGS)
        _state.update { it.copy(testPhase = StartupTestPhase.Running) }

        val options = TestRunOptions(
            configIds = cappedIds,
            runStage3SpeedTest = true,
            runUploadSpeedTest = true,
            speedTestTopN = settings.speedTestTopN,
            concurrencyOverride = settings.testConcurrency,
            stage2TimeoutMs = settings.testTimeoutMs,
            prioritizeForBackground = true
        )

        testingEngine.runTestsFlow(options).collect { progress ->
            when (progress) {
                is TestProgress.Completed -> {
                    _state.update {
                        it.copy(
                            testPhase = StartupTestPhase.Completed(
                                passedCount = progress.summary.stage2PassedCount,
                                failedCount = progress.summary.failedCount
                            )
                        )
                    }
                }
                is TestProgress.Aborted -> {
                    _state.update {
                        it.copy(
                            testPhase = StartupTestPhase.Completed(
                                passedCount = progress.summary.stage2PassedCount,
                                failedCount = progress.summary.failedCount
                            )
                        )
                    }
                }
                is TestProgress.Failed -> {
                    _state.update {
                        it.copy(
                            testPhase = StartupTestPhase.Skipped("Auto-test failed: ${progress.errorMessage}")
                        )
                    }
                }
                TestProgress.Idle, TestProgress.CheckingBaseline, is TestProgress.Running -> Unit
            }
        }
    }

    internal suspend fun runAutoConnectFlow(
        settings: UserSettings,
        ignoreDisabledAutoAfterStartup: Boolean = false
    ) {
        if (!settings.autoConnectEnabled ||
            (!settings.autoConnectAfterStartup && !ignoreDisabledAutoAfterStartup)
        ) {
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Skipped("Auto-connect disabled"))
            }
            return
        }

        if (vpnConnectionManager.userDisconnectedInSession.value) {
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Skipped("User disconnected in this session"))
            }
            return
        }

        if (vpnConnectionManager.userManuallyIntervenedInSession.value && !ignoreDisabledAutoAfterStartup) {
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Skipped("Manual user action active"))
            }
            return
        }

        if (vpnConnectionManager.isTunnelActiveOrConnecting() && !settings.allowSwitchFromActiveServer) {
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Skipped("VPN already active"))
            }
            return
        }

        if (!settings.autoConnectConsentAccepted) {
            _state.update { it.copy(autoConnectPhase = AutoConnectPhase.NeedsConsent) }
            return
        }

        _state.update { it.copy(autoConnectPhase = AutoConnectPhase.SelectingBest) }
        val allEnabled = proxyRepository.getEnabledConfigsSnapshot(settings)
        val ranked = BestServerScorer.rankCandidates(allEnabled, settings, clockMs())
        if (ranked.isEmpty()) {
            _state.update {
                it.copy(autoConnectPhase = AutoConnectPhase.Failed("No verified servers meet criteria"))
            }
            return
        }

        val maxAttempts = if (settings.autoFallbackEnabled) {
            settings.autoConnectMaxAttempts.coerceIn(1, 5)
        } else {
            1
        }
        val candidatesToTry = ranked.take(maxAttempts)

        for ((idx, scored) in candidatesToTry.withIndex()) {
            if (vpnConnectionManager.userDisconnectedInSession.value) {
                _state.update {
                    it.copy(autoConnectPhase = AutoConnectPhase.Skipped("User disconnected"))
                }
                return
            }

            _state.update {
                it.copy(
                    autoConnectPhase = AutoConnectPhase.TryingCandidate(
                        configRemark = scored.config.remark,
                        attempt = idx + 1,
                        maxAttempts = candidatesToTry.size,
                        score = scored.compositeScore
                    )
                )
            }

            val result = vpnConnectionManager.connect(scored.config, isAutoConnect = true)
            when (result) {
                is VpnConnectActionResult.PermissionRequired -> {
                    _state.update {
                        it.copy(autoConnectPhase = AutoConnectPhase.NeedsVpnPermission(scored.config))
                    }
                    return
                }
                is VpnConnectActionResult.Rejected -> continue
                VpnConnectActionResult.Started -> {
                    val outcome = withTimeoutOrNull(CONNECT_ESTABLISH_WAIT_MS) {
                        vpnConnectionManager.vpnState.first { state ->
                            state is VpnState.Connected || state is VpnState.Error || state is VpnState.Disconnected
                        }
                    }
                    if (outcome is VpnState.Connected) {
                        _state.update {
                            it.copy(
                                autoConnectPhase = AutoConnectPhase.Connected(
                                    configRemark = scored.config.remark,
                                    score = scored.compositeScore,
                                    reasonSummary = scored.reasonSummary
                                )
                            )
                        }
                        return
                    }
                }
            }
        }

        _state.update {
            it.copy(autoConnectPhase = AutoConnectPhase.Failed("Auto-connect fallback attempts failed"))
        }
    }

    companion object {
        const val MAX_STARTUP_AUTO_TEST_CONFIGS = 150
        const val CONNECT_ESTABLISH_WAIT_MS = 8_000L
        private const val SYNC_NOTIFICATION_ID = 4099

        @SuppressLint("MissingPermission")
        private fun postSyncNotificationIfAllowed(
            context: Context,
            newlyAdded: Int,
            failed: Int
        ) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val ch = android.app.NotificationChannel(
                    com.example.vpn.VpnNotificationHelper.CHANNEL_ID,
                    context.getString(com.example.R.string.vpn_notification_channel_name),
                    android.app.NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(ch)
            }
            val title = context.getString(com.example.R.string.startup_sync_notif_title)
            val body = context.getString(
                com.example.R.string.startup_sync_notif_body,
                newlyAdded.toString(),
                failed.toString()
            )
            val notification = androidx.core.app.NotificationCompat.Builder(
                context,
                com.example.vpn.VpnNotificationHelper.CHANNEL_ID
            )
                .setSmallIcon(com.example.R.drawable.ic_vpn_tile)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .build()
            manager.notify(SYNC_NOTIFICATION_ID, notification)
        }
    }
}

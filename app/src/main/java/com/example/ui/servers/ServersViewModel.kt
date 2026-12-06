package com.example.ui.servers

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.i18n.SearchNormalizer
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.qr.QrCodeCodec
import com.example.data.collector.CollectionOrchestrator
import com.example.data.collector.ManualImportHandler
import com.example.data.collector.ManualImportPreview
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepoId
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.data.repository.TelegramProxyRepository
import com.example.data.testing.TestingEngine
import com.example.domain.collector.CollectionProgress
import com.example.domain.collector.IpCountryResolver
import com.example.domain.collector.ManualImportOutcome
import com.example.domain.collector.SourceCollectionReport
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SourceType
import com.example.domain.model.TelegramProxy
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.VerificationStatus
import com.example.domain.parser.CountryFlagDetector
import com.example.domain.testing.BestServerScorer
import com.example.domain.testing.ConfigTestOutcome
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunOptions
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import com.example.diagnostics.DiagnosticSanitizer
import com.example.vpn.SwitchReason
import com.example.vpn.VpnConnectActionResult
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnErrorReason
import com.example.vpn.VpnState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

enum class ServersSectionTab {
    SERVERS,
    REPOSITORIES,
    ADD_CONFIG,
    TESTING
}

enum class ServerSortBy {
    COMPOSITE_BEST,
    HEALTH,
    LATENCY,
    DOWNLOAD_SPEED,
    UPLOAD_SPEED,
    COUNTRY,
    PROTOCOL,
    LAST_TESTED,
    NEWEST
}

enum class ServerHealthFilter {
    ALL,
    WORKING,
    FAILED,
    UNTESTED,
    COMPATIBLE_ONLY,
    FAVORITES,
    ENABLED_ONLY
}

data class CountryServerGroup(
    val code: String,
    val flag: String?,
    val totalCount: Int,
    val workingCount: Int,
    val bestLatencyMs: Int?,
    val configs: List<ProxyConfig>
)

data class ServersUiState(
    val allConfigs: List<ProxyConfig> = emptyList(),
    val filteredConfigs: List<ProxyConfig> = emptyList(),
    val countryGroups: List<CountryServerGroup> = emptyList(),
    val sources: List<ConfigSource> = emptyList(),
    val telegramProxies: List<TelegramProxy> = emptyList(),
    val availableCountryCodes: List<String> = emptyList(),
    val compositeScoresById: Map<Long, Int> = emptyMap(),
    val liveOutcomes: Map<Long, ConfigTestOutcome> = emptyMap(),
    val searchQuery: String = "",
    val sortBy: ServerSortBy = ServerSortBy.COMPOSITE_BEST,
    val healthFilter: ServerHealthFilter = ServerHealthFilter.ALL,
    val protocolFilter: ProxyProtocol? = null,
    val countryFilter: String? = null,
    val sourceFilterId: Long? = null,
    val maxPingMs: Int? = null,
    val vpnState: VpnState = VpnState.Disconnected,
    val selectedConfigId: Long? = null,
    val testProgress: TestProgress = TestProgress.Idle,
    val isTestPaused: Boolean = false,
    val runStage3SpeedTest: Boolean = true,
    val collectionProgress: CollectionProgress = CollectionProgress.Idle,
    val isResolvingCountries: Boolean = false,
    val totalCount: Int = 0,
    val workingCount: Int = 0,
    val failedCount: Int = 0,
    val untestedCount: Int = 0,
    val settings: UserSettings = UserSettings(),
    val configCountsBySourceId: Map<Long, Int> = emptyMap(),
    val lastManualImportOutcome: ManualImportOutcome? = null,
    val testStartedAtMs: Long? = null,
    val bestCandidate: ProxyConfig? = null
)

sealed interface ServersUiEvent {
    data object RequestVpnPermission : ServersUiEvent
    data class ConnectRejected(val reason: VpnErrorReason) : ServersUiEvent
    data class DeadConfigsDeleted(val count: Int) : ServersUiEvent
    data class CountriesResolved(val count: Int) : ServersUiEvent
    data class SourceAdded(val source: ConfigSource) : ServersUiEvent
    data class DuplicateSource(val existingName: String) : ServersUiEvent
    data object InvalidSourceInput : ServersUiEvent
    data object CleartextHttpBlocked : ServersUiEvent
    data object QrImageDecodeFailed : ServersUiEvent
    data object DefaultSourcesRestored : ServersUiEvent
    data class SingleCollectionFinished(val report: SourceCollectionReport) : ServersUiEvent
    data class ManualImportFinished(val outcome: ManualImportOutcome) : ServersUiEvent
    data class TelegramProxyChecked(val reachable: Boolean) : ServersUiEvent
    data class GithubMirrorSaved(val valid: Boolean) : ServersUiEvent
    data class TestRunFailed(val message: String) : ServersUiEvent
}

@HiltViewModel
class ServersViewModel private constructor(
    @ApplicationContext private val appContext: Context,
    private val proxyRepository: ProxyRepository,
    private val sourceRepository: SourceRepository,
    private val telegramProxyRepository: TelegramProxyRepository,
    private val collectionOrchestrator: CollectionOrchestrator,
    private val manualImportHandler: ManualImportHandler,
    private val testingEngine: TestingEngine,
    private val ipCountryResolver: IpCountryResolver,
    private val vpnConnectionManager: VpnConnectionManager,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val diagnosticLogger: DiagnosticLogger?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        proxyRepository: ProxyRepository,
        sourceRepository: SourceRepository,
        telegramProxyRepository: TelegramProxyRepository,
        collectionOrchestrator: CollectionOrchestrator,
        manualImportHandler: ManualImportHandler,
        testingEngine: TestingEngine,
        ipCountryResolver: IpCountryResolver,
        vpnConnectionManager: VpnConnectionManager,
        userPreferencesRepository: UserPreferencesRepository,
        diagnosticLogger: DiagnosticLogger
    ) : this(
        appContext = appContext,
        proxyRepository = proxyRepository,
        sourceRepository = sourceRepository,
        telegramProxyRepository = telegramProxyRepository,
        collectionOrchestrator = collectionOrchestrator,
        manualImportHandler = manualImportHandler,
        testingEngine = testingEngine,
        ipCountryResolver = ipCountryResolver,
        vpnConnectionManager = vpnConnectionManager,
        userPreferencesRepository = userPreferencesRepository,
        diagnosticLogger = diagnosticLogger,
        marker = Unit
    )

    constructor(
        appContext: Context,
        proxyRepository: ProxyRepository,
        sourceRepository: SourceRepository,
        telegramProxyRepository: TelegramProxyRepository,
        collectionOrchestrator: CollectionOrchestrator,
        manualImportHandler: ManualImportHandler,
        testingEngine: TestingEngine,
        ipCountryResolver: IpCountryResolver,
        vpnConnectionManager: VpnConnectionManager,
        userPreferencesRepository: UserPreferencesRepository
    ) : this(
        appContext = appContext,
        proxyRepository = proxyRepository,
        sourceRepository = sourceRepository,
        telegramProxyRepository = telegramProxyRepository,
        collectionOrchestrator = collectionOrchestrator,
        manualImportHandler = manualImportHandler,
        testingEngine = testingEngine,
        ipCountryResolver = ipCountryResolver,
        vpnConnectionManager = vpnConnectionManager,
        userPreferencesRepository = userPreferencesRepository,
        diagnosticLogger = null,
        marker = Unit
    )

    private val _searchQuery = MutableStateFlow("")
    private val _sortBy = MutableStateFlow(ServerSortBy.COMPOSITE_BEST)
    private val _healthFilter = MutableStateFlow(ServerHealthFilter.ALL)
    private val _protocolFilter = MutableStateFlow<ProxyProtocol?>(null)
    private val _countryFilter = MutableStateFlow<String?>(null)
    private val _sourceFilterId = MutableStateFlow<Long?>(null)
    private val _maxPingMs = MutableStateFlow<Int?>(null)

    private val _testProgress = MutableStateFlow<TestProgress>(TestProgress.Idle)
    private val _testStartedAtMs = MutableStateFlow<Long?>(null)
    private val _liveOutcomes = MutableStateFlow<Map<Long, ConfigTestOutcome>>(emptyMap())
    private val _runStage3SpeedTest = MutableStateFlow(true)
    private val _collectionProgress = MutableStateFlow<CollectionProgress>(CollectionProgress.Idle)
    private val _lastManualImportOutcome = MutableStateFlow<ManualImportOutcome?>(null)
    private val _pendingQrPreview = MutableStateFlow<ManualImportPreview?>(null)
    val pendingQrPreview: StateFlow<ManualImportPreview?> = _pendingQrPreview

    private val _isResolvingCountries = MutableStateFlow(false)

    private val _events = MutableSharedFlow<ServersUiEvent>(extraBufferCapacity = 12)
    val events: SharedFlow<ServersUiEvent> = _events.asSharedFlow()

    private var activeTestJob: Job? = null
    private var activeBatchJob: Job? = null
    private val nextTestRunId = AtomicLong(0L)
    private val activeTestRunId = AtomicLong(0L)

    private val filterControlsFlow = combine(
        _searchQuery,
        _sortBy,
        _healthFilter,
        _protocolFilter,
        combine(_countryFilter, _sourceFilterId, _maxPingMs) { country, sourceId, maxPing ->
            Triple(country, sourceId, maxPing)
        }
    ) { query, sortBy, healthFilter, protocolFilter, extra ->
        FilterControls(
            query = query,
            sortBy = sortBy,
            healthFilter = healthFilter,
            protocolFilter = protocolFilter,
            countryFilter = extra.first,
            sourceFilterId = extra.second,
            maxPingMs = extra.third
        )
    }

    private val opsFlow = combine(
        combine(_testProgress, _testStartedAtMs, testingEngine.isPaused) { p, startedAt, paused ->
            Triple(p, startedAt, paused)
        },
        _runStage3SpeedTest,
        _liveOutcomes,
        combine(_collectionProgress, _isResolvingCountries, _lastManualImportOutcome) { col, resolving, lastImport ->
            Triple(col, resolving, lastImport)
        }
    ) { (testProgress, testStartedAtMs, isPaused), runSpeed, liveOutcomes, (colProgress, resolving, lastImport) ->
        OpsControls(
            testProgress = testProgress,
            testStartedAtMs = testStartedAtMs,
            isTestPaused = isPaused,
            runStage3SpeedTest = runSpeed,
            liveOutcomes = liveOutcomes,
            collectionProgress = colProgress,
            isResolvingCountries = resolving,
            lastManualImportOutcome = lastImport
        )
    }

    private val dataFlow = combine(
        proxyRepository.observeAllConfigs(),
        sourceRepository.observeAllSources(),
        telegramProxyRepository.observeAll(),
        vpnConnectionManager.vpnState,
        userPreferencesRepository.settingsFlow
    ) { configs, sources, tgProxies, vpnState, settings ->
        DataSnapshot(configs, sources, tgProxies, vpnState, settings)
    }

    val uiState: StateFlow<ServersUiState> = combine(
        dataFlow,
        filterControlsFlow,
        opsFlow
    ) { data, controls, ops ->
        val configs = data.configs
        val settings = data.settings
        val scoresById = configs.associate { cfg ->
            cfg.id to BestServerScorer.scoreSingle(cfg, settings).compositeScore
        }

        val workingCount = configs.count { isWorkingServer(it) }
        val failedCount = configs.count { it.verificationStatus == VerificationStatus.FAILED || it.consecutiveFailures > 0 }
        val untestedCount = configs.count { it.lastTestedAtMs == null && it.verificationStatus == VerificationStatus.UNTESTED }

        val countryCodes = configs.asSequence()
            .mapNotNull { effectiveCountryCode(it) }
            .distinct()
            .sorted()
            .toList()

        val countryGroups = buildCountryGroups(configs)
        val filtered = filterAndSortConfigs(configs, controls, scoresById)

        val activeId = when (val vpn = data.vpnState) {
            is VpnState.Connected -> vpn.config.id
            is VpnState.Connecting -> vpn.config.id
            is VpnState.Switching -> vpn.toConfig.id
            else -> settings.activeConfigId
        }

        val countsBySourceId = configs.asSequence()
            .mapNotNull { it.sourceId }
            .groupingBy { it }
            .eachCount()

        val eligibleCompatible = BuiltInRepositoryRegistry
            .filterEligibleConfigs(configs, data.sources, settings)
            .filter { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        val bestCandidate = BestServerScorer
            .rankCandidates(eligibleCompatible, settings)
            .firstOrNull()
            ?.config
            ?: eligibleCompatible.firstOrNull { isWorkingServer(it) }
            ?: eligibleCompatible.maxByOrNull { scoresById[it.id] ?: 0 }

        ServersUiState(
            allConfigs = configs,
            filteredConfigs = filtered,
            countryGroups = countryGroups,
            sources = data.sources,
            telegramProxies = data.tgProxies,
            availableCountryCodes = countryCodes,
            compositeScoresById = scoresById,
            liveOutcomes = ops.liveOutcomes,
            searchQuery = controls.query,
            sortBy = controls.sortBy,
            healthFilter = controls.healthFilter,
            protocolFilter = controls.protocolFilter,
            countryFilter = controls.countryFilter,
            sourceFilterId = controls.sourceFilterId,
            maxPingMs = controls.maxPingMs,
            vpnState = data.vpnState,
            selectedConfigId = activeId,
            testProgress = ops.testProgress,
            isTestPaused = ops.isTestPaused,
            runStage3SpeedTest = ops.runStage3SpeedTest,
            collectionProgress = ops.collectionProgress,
            isResolvingCountries = ops.isResolvingCountries,
            totalCount = configs.size,
            workingCount = workingCount,
            failedCount = failedCount,
            untestedCount = untestedCount,
            settings = settings,
            configCountsBySourceId = countsBySourceId,
            lastManualImportOutcome = ops.lastManualImportOutcome,
            testStartedAtMs = ops.testStartedAtMs,
            bestCandidate = bestCandidate
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ServersUiState()
    )

    private fun isWorkingServer(cfg: ProxyConfig): Boolean {
        val verified = cfg.verificationStatus == VerificationStatus.PROTOCOL_VALID ||
            cfg.verificationStatus == VerificationStatus.VPN_CONNECTABLE ||
            cfg.verificationStatus == VerificationStatus.FULLY_TESTED
        return (verified || cfg.healthScore > 0) && cfg.consecutiveFailures == 0
    }

    private fun effectiveCountryCode(cfg: ProxyConfig): String? {
        return (cfg.exitCountryCode ?: cfg.hostCountryCode ?: cfg.countryCode)
            ?.trim()
            ?.uppercase(Locale.ROOT)
            ?.takeIf { it.length == 2 }
    }

    private fun buildCountryGroups(configs: List<ProxyConfig>): List<CountryServerGroup> {
        val grouped = configs.groupBy { effectiveCountryCode(it) ?: "UN" }
        return grouped.entries.map { (code, items) ->
            val sortedItems = items.sortedWith(
                compareByDescending<ProxyConfig> { isWorkingServer(it) }
                    .thenByDescending { it.healthScore }
                    .thenBy { it.lastLatencyMs ?: Int.MAX_VALUE }
            )
            CountryServerGroup(
                code = code,
                flag = if (code == "UN") null else CountryFlagDetector.flagForCountryCode(code),
                totalCount = items.size,
                workingCount = items.count { isWorkingServer(it) },
                bestLatencyMs = items.mapNotNull { it.lastLatencyMs }.minOrNull(),
                configs = sortedItems
            )
        }.sortedWith(
            compareBy<CountryServerGroup> { it.code == "UN" }
                .thenByDescending { it.workingCount }
                .thenByDescending { it.totalCount }
                .thenBy { it.code }
        )
    }

    private fun filterAndSortConfigs(
        configs: List<ProxyConfig>,
        controls: FilterControls,
        scoresById: Map<Long, Int>
    ): List<ProxyConfig> {
        val normalizedQuery = SearchNormalizer.normalizeForSearch(controls.query)
        val filtered = configs
            .filter { cfg ->
                when (controls.healthFilter) {
                    ServerHealthFilter.ALL -> true
                    ServerHealthFilter.WORKING -> isWorkingServer(cfg)
                    ServerHealthFilter.FAILED ->
                        cfg.verificationStatus == VerificationStatus.FAILED || cfg.consecutiveFailures > 0
                    ServerHealthFilter.UNTESTED ->
                        cfg.lastTestedAtMs == null && cfg.verificationStatus == VerificationStatus.UNTESTED
                    ServerHealthFilter.COMPATIBLE_ONLY ->
                        SingBoxConfigBuilder.isConfigEngineCompatible(cfg)
                    ServerHealthFilter.FAVORITES -> cfg.isFavorite
                    ServerHealthFilter.ENABLED_ONLY -> cfg.isEnabled
                }
            }
            .filter { cfg -> controls.protocolFilter == null || cfg.protocol == controls.protocolFilter }
            .filter { cfg ->
                when (val cf = controls.countryFilter) {
                    null -> true
                    "UN" -> effectiveCountryCode(cfg) == null
                    else -> effectiveCountryCode(cfg) == cf
                }
            }
            .filter { cfg -> controls.sourceFilterId == null || cfg.sourceId == controls.sourceFilterId }
            .filter { cfg ->
                val cap = controls.maxPingMs ?: return@filter true
                val lat = cfg.lastLatencyMs ?: return@filter false
                lat <= cap
            }
            .filter { cfg ->
                if (normalizedQuery.isEmpty()) {
                    true
                } else {
                    val searchable = SearchNormalizer.normalizeForSearch(
                        listOfNotNull(
                            cfg.remark,
                            cfg.server,
                            cfg.countryCode,
                            cfg.hostCountryCode,
                            cfg.exitCountryCode,
                            cfg.protocol.badgeLabel,
                            cfg.sourceName
                        ).joinToString(" ")
                    )
                    searchable.contains(normalizedQuery)
                }
            }

        val comparator = when (controls.sortBy) {
            ServerSortBy.COMPOSITE_BEST ->
                compareByDescending<ProxyConfig> { it.isFavorite }
                    .thenByDescending { scoresById[it.id] ?: 0 }
                    .thenByDescending { it.healthScore }
                    .thenBy { it.lastLatencyMs ?: Int.MAX_VALUE }
            ServerSortBy.HEALTH ->
                compareByDescending<ProxyConfig> { it.isFavorite }
                    .thenByDescending { it.healthScore }
                    .thenBy { it.lastLatencyMs ?: Int.MAX_VALUE }
            ServerSortBy.LATENCY ->
                compareBy<ProxyConfig> { it.lastLatencyMs ?: Int.MAX_VALUE }
                    .thenByDescending { it.healthScore }
            ServerSortBy.DOWNLOAD_SPEED ->
                compareByDescending<ProxyConfig> { it.lastDownloadSpeedMbps ?: -1.0 }
                    .thenByDescending { it.healthScore }
            ServerSortBy.UPLOAD_SPEED ->
                compareByDescending<ProxyConfig> { it.lastUploadSpeedMbps ?: -1.0 }
                    .thenByDescending { it.healthScore }
            ServerSortBy.COUNTRY ->
                compareBy<ProxyConfig> { effectiveCountryCode(it) ?: "ZZZ" }
                    .thenByDescending { it.healthScore }
            ServerSortBy.PROTOCOL ->
                compareBy<ProxyConfig> { it.protocol.badgeLabel }
                    .thenByDescending { it.healthScore }
            ServerSortBy.LAST_TESTED ->
                compareByDescending<ProxyConfig> { it.lastTestedAtMs ?: 0L }
                    .thenByDescending { it.healthScore }
            ServerSortBy.NEWEST ->
                compareByDescending<ProxyConfig> { it.discoveredAtMs }
        }
        return filtered.sortedWith(comparator)
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortBy(sortBy: ServerSortBy) {
        _sortBy.value = sortBy
    }

    fun setHealthFilter(filter: ServerHealthFilter) {
        _healthFilter.value = filter
    }

    fun setProtocolFilter(protocol: ProxyProtocol?) {
        _protocolFilter.value = protocol
    }

    fun setCountryFilter(countryCode: String?) {
        _countryFilter.value = countryCode
    }

    fun setSourceFilter(sourceId: Long?) {
        _sourceFilterId.value = sourceId
    }

    fun setMaxPingMs(maxPing: Int?) {
        _maxPingMs.value = maxPing
    }

    fun clearAllFilters() {
        _searchQuery.value = ""
        _healthFilter.value = ServerHealthFilter.ALL
        _protocolFilter.value = null
        _countryFilter.value = null
        _sourceFilterId.value = null
        _maxPingMs.value = null
    }

    fun setRunStage3SpeedTest(enabled: Boolean) {
        _runStage3SpeedTest.value = enabled
    }

    // --- Testing Controls ---
    fun startTestAll() = launchTestRun(null)

    fun startTestDelayOnly() = launchTestRun(null, overrideRunSpeedTest = false)

    fun startSpeedTestBatch() = launchTestRun(null, overrideRunSpeedTest = true)

    fun startTestVisible() {
        val visibleIds = uiState.value.filteredConfigs
            .filter { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
            .map { it.id }
        if (visibleIds.isNotEmpty()) {
            launchTestRun(visibleIds)
        }
    }

    fun startTestUntested() {
        val state = uiState.value
        val eligible = BuiltInRepositoryRegistry.filterEligibleConfigs(
            state.allConfigs,
            state.sources,
            state.settings
        )
        val untestedIds = eligible
            .filter { it.lastTestedAtMs == null && SingBoxConfigBuilder.isConfigEngineCompatible(it) }
            .map { it.id }
        if (untestedIds.isNotEmpty()) {
            launchTestRun(untestedIds)
        }
    }

    fun startTestSelected() {
        val state = uiState.value
        val selected = state.selectedConfigId?.let { id ->
            state.allConfigs.firstOrNull { it.id == id && SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        } ?: state.filteredConfigs.firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        if (selected != null) {
            launchTestRun(listOf(selected.id))
        }
    }

    fun testSingleConfig(config: ProxyConfig) {
        launchTestRun(listOf(config.id))
    }

    fun testSingleDelay(config: ProxyConfig) {
        launchTestRun(listOf(config.id), overrideRunSpeedTest = false)
    }

    fun testSingleSpeed(config: ProxyConfig) {
        launchTestRun(listOf(config.id), overrideRunSpeedTest = true)
    }

    private fun launchTestRun(
        configIds: List<Long>?,
        overrideRunSpeedTest: Boolean? = null
    ) {
        val runId = nextTestRunId.incrementAndGet()
        activeTestRunId.set(runId)
        val previousJob = activeTestJob
        val effectiveSpeedTest = overrideRunSpeedTest ?: _runStage3SpeedTest.value
        _liveOutcomes.value = emptyMap()
        _testStartedAtMs.value = System.currentTimeMillis()
        _testProgress.value = TestProgress.CheckingBaseline

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            previousJob?.cancelAndJoin()
            if (activeTestRunId.get() != runId) return@launch

            val options = TestRunOptions(
                configIds = configIds,
                runStage3SpeedTest = effectiveSpeedTest,
                runUploadSpeedTest = effectiveSpeedTest
            )
            var terminalEmitted = false
            try {
                testingEngine.runTestsFlow(options).collect { progress ->
                    if (activeTestRunId.get() != runId) return@collect
                    _testProgress.value = progress
                    when (progress) {
                        is TestProgress.Running -> {
                            progress.latestOutcome?.let { outcome ->
                                _liveOutcomes.update { it + (outcome.configId to outcome) }
                            }
                        }
                        is TestProgress.Completed -> {
                            terminalEmitted = true
                            if (progress.summary.outcomes.isNotEmpty()) {
                                _liveOutcomes.update { existing ->
                                    existing + progress.summary.outcomes.associateBy { it.configId }
                                }
                            }
                        }
                        is TestProgress.Aborted -> {
                            terminalEmitted = true
                            if (progress.summary.outcomes.isNotEmpty()) {
                                _liveOutcomes.update { existing ->
                                    existing + progress.summary.outcomes.associateBy { it.configId }
                                }
                            }
                        }
                        is TestProgress.Failed -> {
                            terminalEmitted = true
                            if (progress.partialOutcomes.isNotEmpty()) {
                                _liveOutcomes.update { existing ->
                                    existing + progress.partialOutcomes.associateBy { it.configId }
                                }
                            }
                            _events.tryEmit(ServersUiEvent.TestRunFailed(progress.errorMessage))
                        }
                        TestProgress.CheckingBaseline, TestProgress.Idle -> Unit
                    }
                }
                if (!terminalEmitted && activeTestRunId.get() == runId) {
                    val safeMsg = "Testing stream ended unexpectedly before completion"
                    diagnosticLogger?.logFailure(
                        type = DiagnosticEventType.BATCH_TEST_FAILED,
                        throwable = IllegalStateException(safeMsg),
                        sessionId = "vm-run-$runId",
                        stage = "ServersViewModel.launchTestRun",
                        flushImmediately = true
                    )
                    _testProgress.value = TestProgress.Failed(
                        errorMessage = safeMsg,
                        partialOutcomes = _liveOutcomes.value.values.toList()
                    )
                    _events.tryEmit(ServersUiEvent.TestRunFailed(safeMsg))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                diagnosticLogger?.logThrowableWithStackTrace(
                    type = DiagnosticEventType.BATCH_TEST_FAILED,
                    throwable = t,
                    sessionId = "vm-run-$runId",
                    stage = "ServersViewModel.launchTestRun",
                    flushImmediately = true
                )
                if (activeTestRunId.get() == runId) {
                    val safeMsg = DiagnosticSanitizer.sanitize(
                        t.message?.takeIf { it.isNotBlank() }
                            ?: t::class.java.simpleName
                            ?: "Testing failed",
                        200
                    )
                    _testProgress.value = TestProgress.Failed(
                        errorMessage = safeMsg,
                        partialOutcomes = _liveOutcomes.value.values.toList()
                    )
                    _events.tryEmit(ServersUiEvent.TestRunFailed(safeMsg))
                }
            } finally {
                if (activeTestRunId.get() == runId) {
                    _testStartedAtMs.value = null
                }
                if (activeTestJob === coroutineContext[Job]) {
                    activeTestJob = null
                }
            }
        }
        activeTestJob = job
        job.start()
    }

    fun pauseTests() = testingEngine.pause()

    fun resumeTests() = testingEngine.resume()

    fun stopTests() {
        activeTestRunId.incrementAndGet()
        activeTestJob?.cancel()
        testingEngine.resume()
        _testProgress.value = TestProgress.Idle
        _testStartedAtMs.value = null
    }

    fun resetTestProgress() {
        if (activeTestJob?.isActive == true) return
        _testProgress.value = TestProgress.Idle
        _testStartedAtMs.value = null
    }

    fun resolveMissingCountries() {
        if (_isResolvingCountries.value) return
        viewModelScope.launch {
            _isResolvingCountries.value = true
            try {
                val resolved = proxyRepository.resolveMissingHostCountries(ipCountryResolver)
                _events.tryEmit(ServersUiEvent.CountriesResolved(resolved))
            } finally {
                _isResolvingCountries.value = false
            }
        }
    }

    // --- Server CRUD & VPN Control ---
    fun activateServer(config: ProxyConfig) {
        viewModelScope.launch {
            if (!config.isEnabled) {
                proxyRepository.setEnabled(config.id, true)
            }
            val current = vpnConnectionManager.vpnState.value
            val result = when (current) {
                is VpnState.Connected,
                is VpnState.Connecting,
                is VpnState.Switching -> vpnConnectionManager.switchTo(config, SwitchReason.MANUAL)
                else -> vpnConnectionManager.connect(config)
            }
            handleConnectResult(result)
        }
    }

    fun activateAutoBest() {
        viewModelScope.launch {
            val state = uiState.value
            val candidate = state.bestCandidate
            val isRunning = vpnConnectionManager.isTunnelActiveOrConnecting()
            if (candidate != null) {
                if (!candidate.isEnabled) {
                    proxyRepository.setEnabled(candidate.id, true)
                }
                val result = if (isRunning) {
                    vpnConnectionManager.switchTo(candidate, SwitchReason.MANUAL)
                } else {
                    vpnConnectionManager.connect(candidate)
                }
                handleConnectResult(result)
            } else {
                userPreferencesRepository.setActiveVpnSession(null, isRunning)
                handleConnectResult(vpnConnectionManager.connectBest())
            }
        }
    }

    private fun handleConnectResult(result: VpnConnectActionResult) {
        when (result) {
            VpnConnectActionResult.Started -> Unit
            is VpnConnectActionResult.PermissionRequired -> _events.tryEmit(ServersUiEvent.RequestVpnPermission)
            is VpnConnectActionResult.Rejected -> _events.tryEmit(ServersUiEvent.ConnectRejected(result.reason))
        }
    }

    fun selectAsPreferred(config: ProxyConfig) {
        viewModelScope.launch {
            val isRunning = vpnConnectionManager.vpnState.value is VpnState.Connected ||
                vpnConnectionManager.vpnState.value is VpnState.Connecting
            userPreferencesRepository.setActiveVpnSession(config.id, isRunning)
        }
    }

    fun toggleFavorite(config: ProxyConfig) {
        viewModelScope.launch { proxyRepository.setFavorite(config.id, !config.isFavorite) }
    }

    fun setEnabled(config: ProxyConfig, enabled: Boolean) {
        viewModelScope.launch { proxyRepository.setEnabled(config.id, enabled) }
    }

    fun updateRemark(configId: Long, newRemark: String) {
        val cleaned = newRemark.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch { proxyRepository.updateRemark(configId, cleaned) }
    }

    fun deleteConfig(configId: Long) {
        viewModelScope.launch {
            val activeId = when (val current = vpnConnectionManager.vpnState.value) {
                is VpnState.Connected -> current.config.id
                is VpnState.Connecting -> current.config.id
                is VpnState.Switching -> current.toConfig.id
                else -> null
            }
            if (activeId == configId) {
                vpnConnectionManager.requestDisconnect(userInitiated = true)
            }
            proxyRepository.deleteConfigs(listOf(configId))
        }
    }

    fun deleteDeadConfigs() {
        viewModelScope.launch {
            val deleted = proxyRepository.deleteDeadConfigs()
            _events.tryEmit(ServersUiEvent.DeadConfigsDeleted(deleted))
        }
    }

    // --- Source & Import Management ---
    fun addTelegramSource(
        channelInput: String,
        displayName: String? = null,
        maxPages: Int = 3,
        recentLimit: Int = 60
    ) {
        viewModelScope.launch {
            val result = sourceRepository.addTelegramSource(channelInput, displayName, maxPages, recentLimit)
            result.fold(
                onSuccess = { _events.tryEmit(ServersUiEvent.SourceAdded(it)) },
                onFailure = { err ->
                    val evt = if (err is SourceRepository.DuplicateSourceException) {
                        ServersUiEvent.DuplicateSource(err.existingName)
                    } else {
                        ServersUiEvent.InvalidSourceInput
                    }
                    _events.tryEmit(evt)
                }
            )
        }
    }

    fun addUrlSource(urlInput: String, type: SourceType, displayName: String? = null) {
        viewModelScope.launch {
            val result = sourceRepository.addUrlSource(urlInput, type, displayName)
            result.fold(
                onSuccess = { _events.tryEmit(ServersUiEvent.SourceAdded(it)) },
                onFailure = { err ->
                    val evt = when (err) {
                        is SourceRepository.DuplicateSourceException -> ServersUiEvent.DuplicateSource(err.existingName)
                        is SourceRepository.CleartextHttpException -> ServersUiEvent.CleartextHttpBlocked
                        else -> ServersUiEvent.InvalidSourceInput
                    }
                    _events.tryEmit(evt)
                }
            )
        }
    }

    fun updateTelegramSettings(sourceId: Long, displayName: String, maxPages: Int, recentLimit: Int) {
        viewModelScope.launch {
            sourceRepository.updateTelegramSettings(sourceId, displayName, maxPages, recentLimit)
        }
    }

    fun updateUrlSourceDetails(sourceId: Long, displayName: String, urlInput: String) {
        viewModelScope.launch {
            val res = sourceRepository.updateUrlSourceDetails(sourceId, displayName, urlInput)
            res.onFailure { err ->
                val evt = when (err) {
                    is SourceRepository.DuplicateSourceException -> ServersUiEvent.DuplicateSource(err.existingName)
                    is SourceRepository.CleartextHttpException -> ServersUiEvent.CleartextHttpBlocked
                    else -> ServersUiEvent.InvalidSourceInput
                }
                _events.tryEmit(evt)
            }
        }
    }

    fun setSourceEnabled(sourceId: Long, enabled: Boolean) {
        viewModelScope.launch { sourceRepository.setEnabled(sourceId, enabled) }
    }

    fun deleteSource(sourceId: Long) {
        viewModelScope.launch { sourceRepository.deleteSource(sourceId) }
    }

    fun restoreDefaultSources() {
        viewModelScope.launch {
            sourceRepository.initializeBuiltInSources(forceRestoreMissing = true)
            _events.tryEmit(ServersUiEvent.DefaultSourcesRestored)
        }
    }

    fun setUseAllRepositories(useAll: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setUseAllRepositories(useAll)
        }
    }

    fun setBuiltInRepositorySelected(repoKey: String, selected: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setBuiltInRepositorySelected(repoKey, selected)
        }
    }

    fun setGithubMirrorBaseUrl(url: String) {
        viewModelScope.launch {
            val saved = userPreferencesRepository.setGithubMirrorBaseUrl(url)
            _events.tryEmit(ServersUiEvent.GithubMirrorSaved(saved))
        }
    }

    fun collectSingleSource(sourceId: Long) {
        viewModelScope.launch {
            val report = collectionOrchestrator.collectSource(sourceId)
            if (report != null) {
                _events.tryEmit(ServersUiEvent.SingleCollectionFinished(report))
            }
        }
    }

    fun collectRepository(repoId: BuiltInRepoId) {
        activeBatchJob?.cancel()
        activeBatchJob = viewModelScope.launch {
            collectionOrchestrator.collectRepositoryFlow(repoId).collect { progress ->
                _collectionProgress.value = progress
            }
        }
    }

    fun collectAllEnabled() {
        activeBatchJob?.cancel()
        activeBatchJob = viewModelScope.launch {
            collectionOrchestrator.collectAllEnabledFlow().collect { progress ->
                _collectionProgress.value = progress
            }
        }
    }

    fun cancelBatchCollection() {
        activeBatchJob?.cancel()
        activeBatchJob = null
        _collectionProgress.value = CollectionProgress.Idle
    }

    fun importClipboardOrText(rawText: String, sourceLabel: String = "Manual") {
        viewModelScope.launch {
            val outcome = manualImportHandler.importText(
                rawText = rawText,
                sourceLabel = sourceLabel,
                origin = SourceType.MANUAL_CLIPBOARD
            )
            _lastManualImportOutcome.value = outcome
            _events.tryEmit(ServersUiEvent.ManualImportFinished(outcome))
        }
    }

    fun previewQrPayload(payload: String, sourceLabel: String = "QR") {
        viewModelScope.launch {
            _pendingQrPreview.value = manualImportHandler.previewImport(payload, sourceLabel)
        }
    }

    fun decodeQrFromImageUri(uri: Uri) {
        viewModelScope.launch {
            val decoded = QrCodeCodec.decodeQrFromUri(appContext, uri)
            decoded.fold(
                onSuccess = { payload ->
                    _pendingQrPreview.value = manualImportHandler.previewImport(payload, "QR Image")
                },
                onFailure = { _events.tryEmit(ServersUiEvent.QrImageDecodeFailed) }
            )
        }
    }

    fun confirmQrPreviewImport() {
        val preview = _pendingQrPreview.value ?: return
        _pendingQrPreview.value = null
        viewModelScope.launch {
            val subUrl = preview.detectedSubscriptionUrl
            if (subUrl != null && preview.newConfigs.isEmpty()) {
                addUrlSource(subUrl, SourceType.SUBSCRIPTION_URL, null)
            } else {
                val outcome = manualImportHandler.commitPreview(preview, origin = SourceType.MANUAL_QR)
                _lastManualImportOutcome.value = outcome
                _events.tryEmit(ServersUiEvent.ManualImportFinished(outcome))
            }
        }
    }

    fun dismissQrPreview() {
        _pendingQrPreview.value = null
    }

    fun importFromFileUri(uri: Uri, sourceLabel: String = "File") {
        viewModelScope.launch {
            val outcome = manualImportHandler.importFromFileUri(uri, sourceLabel)
            _lastManualImportOutcome.value = outcome
            _events.tryEmit(ServersUiEvent.ManualImportFinished(outcome))
        }
    }

    // --- Telegram MTProto Proxies (strictly isolated from VPN server list) ---
    fun checkTelegramProxy(id: Long) {
        viewModelScope.launch {
            val ok = telegramProxyRepository.checkTcpReachability(id)
            _events.tryEmit(ServersUiEvent.TelegramProxyChecked(ok))
        }
    }

    fun deleteTelegramProxy(id: Long) {
        viewModelScope.launch { telegramProxyRepository.deleteById(id) }
    }

    private data class FilterControls(
        val query: String,
        val sortBy: ServerSortBy,
        val healthFilter: ServerHealthFilter,
        val protocolFilter: ProxyProtocol?,
        val countryFilter: String?,
        val sourceFilterId: Long?,
        val maxPingMs: Int?
    )

    private data class OpsControls(
        val testProgress: TestProgress,
        val testStartedAtMs: Long?,
        val isTestPaused: Boolean,
        val runStage3SpeedTest: Boolean,
        val liveOutcomes: Map<Long, ConfigTestOutcome>,
        val collectionProgress: CollectionProgress,
        val isResolvingCountries: Boolean,
        val lastManualImportOutcome: ManualImportOutcome?
    )

    private data class DataSnapshot(
        val configs: List<ProxyConfig>,
        val sources: List<ConfigSource>,
        val tgProxies: List<TelegramProxy>,
        val vpnState: VpnState,
        val settings: UserSettings
    )
}

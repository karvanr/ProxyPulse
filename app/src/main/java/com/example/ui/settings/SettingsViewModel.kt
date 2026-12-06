package com.example.ui.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.CalendarMode
import com.example.core.i18n.LocaleManager
import com.example.core.i18n.NumeralsMode
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.proxy.SplitTunnelMode
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.ProxyRepository
import com.example.diagnostics.DiagnosticLogger
import com.example.domain.model.ProxyProtocol
import com.example.vpn.SwitchReason
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnState
import com.example.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val iconBitmap: ImageBitmap? = null,
    val isInstalled: Boolean = true
)

data class SplitTunnelPartition(
    val visibleInstalledApps: List<InstalledAppEntry>,
    val unavailableSelectedPackages: List<String>
)

data class SettingsDataSummary(
    val totalConfigsCount: Int = 0,
    val failedConfigsCount: Int = 0,
    val historyCount: Int = 0,
    val singBoxCacheBytes: Long = 0L
)

sealed interface SettingsFeedback {
    data class ClearedFailedConfigs(val count: Int) : SettingsFeedback
    data class ClearedTestHistory(val count: Int) : SettingsFeedback
    data object ClearedCache : SettingsFeedback
    data object ClearedTombstones : SettingsFeedback
    data object ClearedDiagnostics : SettingsFeedback
    data object DiagnosticsExportFailed : SettingsFeedback
    data object SettingsSaved : SettingsFeedback
    data object RoutingReconnectApplied : SettingsFeedback
    data object InvalidTelegramMirrorUrl : SettingsFeedback
}

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val dataSummary: SettingsDataSummary = SettingsDataSummary(),
    val supportsTlsFragment: Boolean = false,
    val coreName: String = "",
    val isCoreAvailable: Boolean = false,
    val isVpnActive: Boolean = false,
    val routingReconnectRequired: Boolean = false
)

@HiltViewModel
class SettingsViewModel private constructor(
    @ApplicationContext private val appContext: Context,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val localeManager: LocaleManager,
    private val workScheduler: WorkScheduler,
    private val proxyRepository: ProxyRepository,
    private val vpnConnectionManager: VpnConnectionManager,
    singBoxConfigBuilder: SingBoxConfigBuilder,
    proxyCore: ProxyCore,
    private val diagnosticLogger: DiagnosticLogger?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        userPreferencesRepository: UserPreferencesRepository,
        localeManager: LocaleManager,
        workScheduler: WorkScheduler,
        proxyRepository: ProxyRepository,
        vpnConnectionManager: VpnConnectionManager,
        singBoxConfigBuilder: SingBoxConfigBuilder,
        proxyCore: ProxyCore,
        diagnosticLogger: DiagnosticLogger
    ) : this(
        appContext = appContext,
        userPreferencesRepository = userPreferencesRepository,
        localeManager = localeManager,
        workScheduler = workScheduler,
        proxyRepository = proxyRepository,
        vpnConnectionManager = vpnConnectionManager,
        singBoxConfigBuilder = singBoxConfigBuilder,
        proxyCore = proxyCore,
        diagnosticLogger = diagnosticLogger,
        marker = Unit
    )

    constructor(
        appContext: Context,
        userPreferencesRepository: UserPreferencesRepository,
        localeManager: LocaleManager,
        workScheduler: WorkScheduler,
        proxyRepository: ProxyRepository,
        vpnConnectionManager: VpnConnectionManager,
        singBoxConfigBuilder: SingBoxConfigBuilder,
        proxyCore: ProxyCore
    ) : this(
        appContext = appContext,
        userPreferencesRepository = userPreferencesRepository,
        localeManager = localeManager,
        workScheduler = workScheduler,
        proxyRepository = proxyRepository,
        vpnConnectionManager = vpnConnectionManager,
        singBoxConfigBuilder = singBoxConfigBuilder,
        proxyCore = proxyCore,
        diagnosticLogger = null,
        marker = Unit
    )

    private val supportsTlsFragment = singBoxConfigBuilder.supportsTlsFragment()
    private val coreName = proxyCore.coreName
    private val isCoreAvailable = proxyCore.isCoreBinaryAvailable()

    private val _cacheBytes = MutableStateFlow(computeSingBoxCacheBytes())
    private val _installedApps = MutableStateFlow<List<InstalledAppEntry>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppEntry>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _routingReconnectRequired = MutableStateFlow(false)

    private val _feedback = MutableStateFlow<SettingsFeedback?>(null)
    val feedback: StateFlow<SettingsFeedback?> = _feedback.asStateFlow()

    private val _diagnosticReport = MutableStateFlow("")
    val diagnosticReport: StateFlow<String> = _diagnosticReport.asStateFlow()

    init {
        viewModelScope.launch {
            vpnConnectionManager.vpnState.collect { state ->
                if (!isVpnStateActive(state)) {
                    _routingReconnectRequired.value = false
                }
            }
        }
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        userPreferencesRepository.settingsFlow,
        proxyRepository.observeAllConfigs(),
        proxyRepository.observeRecentTestResults(limit = 500),
        _cacheBytes,
        combine(vpnConnectionManager.vpnState, _routingReconnectRequired) { vpn, reconnectNeeded ->
            isVpnStateActive(vpn) to reconnectNeeded
        }
    ) { settings, configs, history, cacheBytes, (vpnActive, reconnectNeeded) ->
        SettingsUiState(
            settings = settings,
            dataSummary = SettingsDataSummary(
                totalConfigsCount = configs.size,
                failedConfigsCount = configs.count { it.consecutiveFailures > 0 && !it.isFavorite },
                historyCount = history.size,
                singBoxCacheBytes = cacheBytes
            ),
            supportsTlsFragment = supportsTlsFragment,
            coreName = coreName,
            isCoreAvailable = isCoreAvailable,
            isVpnActive = vpnActive,
            routingReconnectRequired = vpnActive && reconnectNeeded
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(
            supportsTlsFragment = supportsTlsFragment,
            coreName = coreName,
            isCoreAvailable = isCoreAvailable
        )
    )

    fun loadInstalledAppsIfNeeded() {
        if (_isLoadingApps.value) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val pm = appContext.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val resolved = runCatching {
                        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    }.getOrDefault(emptyList())

                    val entriesByPkg = LinkedHashMap<String, InstalledAppEntry>()
                    for (info in resolved) {
                        val pkg = info.activityInfo?.packageName ?: continue
                        if (pkg == appContext.packageName || entriesByPkg.containsKey(pkg)) continue
                        val label = runCatching { info.loadLabel(pm).toString() }
                            .getOrDefault(pkg)
                            .ifBlank { pkg }
                        val icon = runCatching {
                            info.loadIcon(pm)
                                ?.toBitmap(width = APP_ICON_SIZE_PX, height = APP_ICON_SIZE_PX)
                                ?.asImageBitmap()
                        }.getOrNull()
                        entriesByPkg[pkg] = InstalledAppEntry(
                            packageName = pkg,
                            label = label,
                            iconBitmap = icon,
                            isInstalled = true
                        )
                    }

                    // Resolve any already-saved split-tunnel package (e.g. non-launcher system app)
                    // via getApplicationInfo so it shows cleanly with its real label & icon if installed.
                    val savedPackages = userPreferencesRepository.getCurrentSettings().splitTunnelPackages
                    for (pkg in savedPackages) {
                        if (pkg.isBlank() || pkg == appContext.packageName || entriesByPkg.containsKey(pkg)) {
                            continue
                        }
                        val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                        if (appInfo != null) {
                            val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                                .getOrDefault(pkg)
                                .ifBlank { pkg }
                            val icon = runCatching {
                                pm.getApplicationIcon(appInfo)
                                    .toBitmap(width = APP_ICON_SIZE_PX, height = APP_ICON_SIZE_PX)
                                    .asImageBitmap()
                            }.getOrNull()
                            entriesByPkg[pkg] = InstalledAppEntry(
                                packageName = pkg,
                                label = label,
                                iconBitmap = icon,
                                isInstalled = true
                            )
                        }
                    }

                    entriesByPkg.values.sortedBy { it.label.lowercase() }
                }
                _installedApps.value = loaded
            } finally {
                _isLoadingApps.value = false
            }
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            userPreferencesRepository.setLanguage(language)
            localeManager.applyLanguage(language)
        }
    }

    fun setNumeralsMode(mode: NumeralsMode) {
        viewModelScope.launch { userPreferencesRepository.setNumeralsMode(mode) }
    }

    fun setCalendarMode(mode: CalendarMode) {
        viewModelScope.launch { userPreferencesRepository.setCalendarMode(mode) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { userPreferencesRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setDynamicColor(enabled) }
    }

    fun setKillSwitchEnabled(enabled: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setKillSwitchEnabled(enabled) }
    }

    fun setAutoSwitchEnabled(enabled: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setAutoSwitchEnabled(enabled) }
    }

    fun setTlsFragmentEnabled(enabled: Boolean) {
        if (!supportsTlsFragment) return
        viewModelScope.launch { userPreferencesRepository.setTlsFragmentEnabled(enabled) }
    }

    fun saveDnsSettings(
        primaryDns: String,
        fallbackDns: String,
        enableIpv6: Boolean,
        dnsLeakPrevention: Boolean
    ) {
        viewModelScope.launch {
            val previous = userPreferencesRepository.getCurrentSettings()
            userPreferencesRepository.setDnsSettings(
                primary = primaryDns,
                fallback = fallbackDns,
                enableIpv6 = enableIpv6,
                leakPrevention = dnsLeakPrevention
            )
            val changed = previous.primaryDns != primaryDns.trim().ifEmpty { previous.primaryDns } ||
                previous.fallbackDns != fallbackDns.trim().ifEmpty { previous.fallbackDns } ||
                previous.enableIpv6 != enableIpv6 ||
                previous.dnsLeakPrevention != dnsLeakPrevention
            if (changed && isVpnStateActive(vpnConnectionManager.vpnState.value)) {
                _routingReconnectRequired.value = true
            }
            _feedback.value = SettingsFeedback.SettingsSaved
        }
    }

    fun saveSplitTunnelConfig(mode: SplitTunnelMode, packages: Set<String>) {
        viewModelScope.launch {
            val cleaned = packages.map { it.trim() }
                .filter { it.isNotEmpty() && it != appContext.packageName }
                .toSet()
            val previous = userPreferencesRepository.getCurrentSettings()
            userPreferencesRepository.setSplitTunnelConfig(mode, cleaned)
            val changed = previous.splitTunnelMode != mode || previous.splitTunnelPackages != cleaned
            if (changed && isVpnStateActive(vpnConnectionManager.vpnState.value)) {
                _routingReconnectRequired.value = true
            }
            _feedback.value = SettingsFeedback.SettingsSaved
            // Refresh app list if newly entered custom packages need resolution
            loadInstalledAppsIfNeeded()
        }
    }

    fun reconnectToApplyRouting() {
        viewModelScope.launch {
            val state = vpnConnectionManager.vpnState.value
            val activeCfg = when (state) {
                is VpnState.Connected -> state.config
                is VpnState.Connecting -> state.config
                is VpnState.Switching -> state.toConfig
                is VpnState.Error -> state.lastConfig
                VpnState.Disconnected -> null
            }
            _routingReconnectRequired.value = false
            if (activeCfg != null) {
                vpnConnectionManager.switchTo(activeCfg, SwitchReason.MANUAL)
                _feedback.value = SettingsFeedback.RoutingReconnectApplied
            } else if (isVpnStateActive(state)) {
                vpnConnectionManager.connectBest()
                _feedback.value = SettingsFeedback.RoutingReconnectApplied
            }
        }
    }

    fun setAutoUpdateSettings(enabled: Boolean, intervalMinutes: Int) {
        viewModelScope.launch {
            userPreferencesRepository.setAutoUpdateSettings(enabled, intervalMinutes)
            workScheduler.scheduleOrUpdatePeriodicSync(intervalMinutes, enabled)
        }
    }

    fun setTestConcurrency(concurrency: Int) {
        viewModelScope.launch { userPreferencesRepository.setTestConcurrency(concurrency) }
    }

    fun setTestTimeoutMs(timeoutMs: Int) {
        viewModelScope.launch { userPreferencesRepository.setTestTimeoutMs(timeoutMs) }
    }

    fun setAutomationPreferences(
        autoSyncOnLaunch: Boolean,
        autoTestNewOnLaunch: Boolean,
        autoTestUntestedOnNextSync: Boolean,
        syncNotificationsEnabled: Boolean,
        syncRetryOnNetworkReturn: Boolean
    ) {
        viewModelScope.launch {
            userPreferencesRepository.setAutomationPreferences(
                autoSyncOnLaunch = autoSyncOnLaunch,
                autoTestNewOnLaunch = autoTestNewOnLaunch,
                autoTestUntestedOnNextSync = autoTestUntestedOnNextSync,
                syncNotificationsEnabled = syncNotificationsEnabled,
                syncRetryOnNetworkReturn = syncRetryOnNetworkReturn
            )
        }
    }

    fun setAutoConnectSettings(
        autoConnectEnabled: Boolean,
        autoSelectBestEnabled: Boolean,
        autoConnectAfterStartup: Boolean,
        autoFallbackEnabled: Boolean,
        maxAttempts: Int,
        minQuality: Int,
        maxAgeHours: Int,
        allowSwitchFromActiveServer: Boolean
    ) {
        viewModelScope.launch {
            userPreferencesRepository.setAutoConnectSettings(
                autoConnectEnabled = autoConnectEnabled,
                autoSelectBestEnabled = autoSelectBestEnabled,
                autoConnectAfterStartup = autoConnectAfterStartup,
                autoFallbackEnabled = autoFallbackEnabled,
                maxAttempts = maxAttempts,
                minQuality = minQuality,
                maxAgeHours = maxAgeHours,
                allowSwitchFromActiveServer = allowSwitchFromActiveServer
            )
        }
    }

    fun setAutoConnectFilters(
        preferredProtocol: ProxyProtocol?,
        preferredCountries: Set<String>,
        excludedCountries: Set<String>
    ) {
        viewModelScope.launch {
            userPreferencesRepository.setAutoConnectFilters(
                preferredProtocol = preferredProtocol,
                preferredCountries = preferredCountries,
                excludedCountries = excludedCountries
            )
            _feedback.value = SettingsFeedback.SettingsSaved
        }
    }

    fun setScoringWeights(
        latency: Int,
        download: Int,
        packetLoss: Int,
        stability: Int,
        upload: Int
    ) {
        viewModelScope.launch {
            userPreferencesRepository.setScoringWeights(
                latency = latency,
                download = download,
                packetLoss = packetLoss,
                stability = stability,
                upload = upload
            )
            _feedback.value = SettingsFeedback.SettingsSaved
        }
    }

    fun resetAutoConnectConsent() {
        viewModelScope.launch {
            userPreferencesRepository.setAutoConnectConsentAccepted(false)
            _feedback.value = SettingsFeedback.SettingsSaved
        }
    }

    fun setSpeedTestTopN(topN: Int) {
        viewModelScope.launch { userPreferencesRepository.setSpeedTestTopN(topN) }
    }

    fun setSkipSpeedTestOnMetered(skip: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setSkipSpeedTestOnMetered(skip) }
    }

    fun setAutoRemoveFailureThreshold(threshold: Int) {
        viewModelScope.launch { userPreferencesRepository.setAutoRemoveFailureThreshold(threshold) }
    }

    fun saveTelegramMirrorBaseUrl(url: String) {
        viewModelScope.launch {
            val saved = userPreferencesRepository.setTelegramMirrorBaseUrl(url)
            _feedback.value = if (saved) {
                SettingsFeedback.SettingsSaved
            } else {
                SettingsFeedback.InvalidTelegramMirrorUrl
            }
        }
    }

    fun saveBaselineProbeUrls(multilineUrls: String) {
        viewModelScope.launch {
            val parsed = multilineUrls.lines().map { it.trim() }.filter { it.isNotEmpty() }
            userPreferencesRepository.setBaselineProbeUrls(parsed)
            _feedback.value = SettingsFeedback.SettingsSaved
        }
    }

    fun clearDeadConfigs() {
        viewModelScope.launch {
            val count = proxyRepository.deleteDeadConfigs()
            _feedback.value = SettingsFeedback.ClearedFailedConfigs(count)
        }
    }

    fun clearTestHistory() {
        viewModelScope.launch {
            val count = proxyRepository.clearTestHistory()
            _feedback.value = SettingsFeedback.ClearedTestHistory(count)
        }
    }

    fun clearTombstones() {
        viewModelScope.launch {
            proxyRepository.clearTombstones()
            _feedback.value = SettingsFeedback.ClearedTombstones
        }
    }

    fun clearSingBoxCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val tempDir = File(appContext.cacheDir, "singbox_tmp")
                if (tempDir.exists()) {
                    tempDir.listFiles()?.forEach { it.deleteRecursively() }
                }
            }
            _cacheBytes.value = computeSingBoxCacheBytes()
            _feedback.value = SettingsFeedback.ClearedCache
        }
    }

    fun refreshDiagnosticReport() {
        val logger = diagnosticLogger ?: return
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                logger.buildSanitizedDiagnosticReport()
            }
            _diagnosticReport.value = report
        }
    }

    fun shareDiagnostics(onReady: (Intent) -> Unit) {
        val logger = diagnosticLogger ?: run {
            _feedback.value = SettingsFeedback.DiagnosticsExportFailed
            return
        }
        viewModelScope.launch {
            val intent = withContext(Dispatchers.IO) {
                runCatching {
                    val file = logger.exportDiagnosticsFile(appContext.cacheDir)
                    val uri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        file
                    )
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }.getOrNull()
            }
            if (intent != null) {
                onReady(intent)
            } else {
                _feedback.value = SettingsFeedback.DiagnosticsExportFailed
            }
        }
    }

    fun clearDiagnostics() {
        val logger = diagnosticLogger ?: return
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                logger.clearDiagnostics()
                logger.buildSanitizedDiagnosticReport()
            }
            _diagnosticReport.value = report
            _feedback.value = SettingsFeedback.ClearedDiagnostics
        }
    }

    fun clearFeedback() {
        _feedback.value = null
    }

    private fun computeSingBoxCacheBytes(): Long {
        val tempDir = File(appContext.cacheDir, "singbox_tmp")
        if (!tempDir.exists()) return 0L
        return tempDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        private const val APP_ICON_SIZE_PX = 72

        fun isVpnStateActive(state: VpnState): Boolean = when (state) {
            is VpnState.Connected,
            is VpnState.Connecting,
            is VpnState.Switching -> true
            is VpnState.Error -> state.killSwitchHoldingTun
            VpnState.Disconnected -> false
        }

        fun partitionSplitTunnelPackages(
            installedApps: List<InstalledAppEntry>,
            selectedPackages: Set<String>
        ): SplitTunnelPartition {
            val installedPkgSet = installedApps.filter { it.isInstalled }.mapTo(HashSet()) { it.packageName }
            val unavailable = selectedPackages
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it !in installedPkgSet }
                .sorted()
                .toList()
            return SplitTunnelPartition(
                visibleInstalledApps = installedApps,
                unavailableSelectedPackages = unavailable
            )
        }
    }
}

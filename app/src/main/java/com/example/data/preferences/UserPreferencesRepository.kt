package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.CalendarMode
import com.example.core.i18n.NumeralsMode
import com.example.core.proxy.SplitTunnelMode
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.collector.RedirectLimitInterceptor
import com.example.data.collector.TelegramHtmlParser
import com.example.domain.model.ProxyProtocol
import com.example.domain.testing.ConcurrencyPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

private val Context.userPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "proxypulse_settings"
)

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    AMOLED
}

data class UserSettings(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val numeralsMode: NumeralsMode = NumeralsMode.AUTO,
    val calendarMode: CalendarMode = CalendarMode.AUTO,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val testConcurrency: Int = ConcurrencyPolicy.STANDARD_DEFAULT_CONCURRENCY,
    val testTimeoutMs: Int = 5_500,
    val speedTestTopN: Int = 5,
    val skipSpeedTestOnMetered: Boolean = true,
    val autoUpdateEnabled: Boolean = true,
    val autoUpdateIntervalMinutes: Int = 30,
    val autoRemoveFailureThreshold: Int = 5,
    val baselineProbeUrls: List<String> = DEFAULT_BASELINE_PROBE_URLS,
    val telegramMirrorBaseUrl: String = TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL,
    val primaryDns: String = "1.1.1.1",
    val fallbackDns: String = "8.8.8.8",
    val enableIpv6: Boolean = false,
    val dnsLeakPrevention: Boolean = true,
    val enableTlsFragment: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val autoSwitchEnabled: Boolean = true,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
    val splitTunnelPackages: Set<String> = emptySet(),
    val activeConfigId: Long? = null,
    val lastRequestedVpnRunning: Boolean = false,
    val loggingEnabled: Boolean = true,
    // Phase 7 — Task 1 / Task 5: Startup & Automation settings
    val builtInSourcesSeeded: Boolean = false,
    val autoSyncOnLaunch: Boolean = true,
    val autoTestNewOnLaunch: Boolean = true,
    val autoTestUntestedOnNextSync: Boolean = true,
    val syncNotificationsEnabled: Boolean = false,
    val syncRetryOnNetworkReturn: Boolean = true,
    // Phase 7 — Task 15: Automatic Connection & Best-Server Selection
    val autoConnectConsentAccepted: Boolean = false,
    val autoConnectEnabled: Boolean = true,
    val autoSelectBestEnabled: Boolean = true,
    val autoConnectAfterStartup: Boolean = true,
    val autoFallbackEnabled: Boolean = true,
    val autoConnectMaxAttempts: Int = 3,
    val minAcceptableQuality: Int = 40,
    val maxTestResultAgeHours: Int = 24,
    val preferredProtocol: ProxyProtocol? = null,
    val preferredCountries: Set<String> = emptySet(),
    val excludedCountries: Set<String> = emptySet(),
    val allowSwitchFromActiveServer: Boolean = false,
    val weightLatency: Int = 30,
    val weightDownload: Int = 25,
    val weightPacketLoss: Int = 20,
    val weightStability: Int = 15,
    val weightUpload: Int = 10,
    // Accessibility: when true, non-essential motion (connection glow, selection,
    // sync shimmer) is suppressed to reduce battery use and motion sensitivity.
    val reduceAnimations: Boolean = false,
    // Repository selector, upgrade-safe built-in seeding, and optional GitHub mirror
    val useAllRepositories: Boolean = true,
    val selectedBuiltInRepos: Set<String> = DEFAULT_SELECTED_BUILT_IN_REPOS,
    val seededBuiltInGroups: Set<String> = emptySet(),
    val githubMirrorBaseUrl: String = ""
) {
    fun toVpnTunnelConfig(): VpnTunnelConfig = VpnTunnelConfig(
        primaryDns = primaryDns,
        fallbackDns = fallbackDns,
        enableIpv6 = enableIpv6,
        dnsLeakPrevention = dnsLeakPrevention,
        enableTlsFragment = enableTlsFragment,
        splitTunnelMode = splitTunnelMode,
        splitTunnelPackages = splitTunnelPackages
    )

    companion object {
        val DEFAULT_BASELINE_PROBE_URLS = listOf(
            "https://www.gstatic.com/generate_204",
            "https://cp.cloudflare.com/generate_204"
        )
        val DEFAULT_SELECTED_BUILT_IN_REPOS = setOf("tgproto", "barryfar", "igareck")
    }
}

@Singleton
class UserPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val deviceDefaultConcurrency: Int
) {
    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        dataStore = context.userPrefsDataStore,
        deviceDefaultConcurrency = ConcurrencyPolicy.defaultForContext(context)
    )

    private object Keys {
        val LANGUAGE = stringPreferencesKey("app_language")
        val NUMERALS_MODE = stringPreferencesKey("numerals_mode")
        val CALENDAR_MODE = stringPreferencesKey("calendar_mode")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val TEST_CONCURRENCY = intPreferencesKey("test_concurrency")
        val TEST_TIMEOUT_MS = intPreferencesKey("test_timeout_ms")
        val SPEED_TEST_TOP_N = intPreferencesKey("speed_test_top_n")
        val SKIP_SPEED_ON_METERED = booleanPreferencesKey("skip_speed_test_on_metered")
        val AUTO_UPDATE_ENABLED = booleanPreferencesKey("auto_update_enabled")
        val AUTO_UPDATE_INTERVAL_MIN = intPreferencesKey("auto_update_interval_minutes")
        val AUTO_REMOVE_FAILURES = intPreferencesKey("auto_remove_failure_threshold")
        val BASELINE_PROBE_URLS = stringPreferencesKey("baseline_probe_urls")
        val TELEGRAM_MIRROR_BASE_URL = stringPreferencesKey("telegram_mirror_base_url")
        val PRIMARY_DNS = stringPreferencesKey("primary_dns")
        val FALLBACK_DNS = stringPreferencesKey("fallback_dns")
        val ENABLE_IPV6 = booleanPreferencesKey("enable_ipv6")
        val DNS_LEAK_PREVENTION = booleanPreferencesKey("dns_leak_prevention")
        val ENABLE_TLS_FRAGMENT = booleanPreferencesKey("enable_tls_fragment")
        val KILL_SWITCH_ENABLED = booleanPreferencesKey("kill_switch_enabled")
        val AUTO_SWITCH_ENABLED = booleanPreferencesKey("auto_switch_enabled")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val SPLIT_TUNNEL_PACKAGES = stringPreferencesKey("split_tunnel_packages")
        val ACTIVE_CONFIG_ID = longPreferencesKey("active_config_id")
        val LAST_REQUESTED_VPN_RUNNING = booleanPreferencesKey("last_requested_vpn_running")
        val LOGGING_ENABLED = booleanPreferencesKey("logging_enabled")
        val BUILT_IN_SOURCES_SEEDED = booleanPreferencesKey("built_in_sources_seeded")
        val AUTO_SYNC_ON_LAUNCH = booleanPreferencesKey("auto_sync_on_launch")
        val AUTO_TEST_NEW_ON_LAUNCH = booleanPreferencesKey("auto_test_new_on_launch")
        val AUTO_TEST_UNTESTED_PENDING = booleanPreferencesKey("auto_test_untested_pending")
        val SYNC_NOTIFICATIONS_ENABLED = booleanPreferencesKey("sync_notifications_enabled")
        val SYNC_RETRY_ON_NETWORK = booleanPreferencesKey("sync_retry_on_network_return")
        val AUTO_CONNECT_CONSENT_ACCEPTED = booleanPreferencesKey("auto_connect_consent_accepted")
        val AUTO_CONNECT_ENABLED = booleanPreferencesKey("auto_connect_enabled")
        val AUTO_SELECT_BEST_ENABLED = booleanPreferencesKey("auto_select_best_enabled")
        val AUTO_CONNECT_AFTER_STARTUP = booleanPreferencesKey("auto_connect_after_startup")
        val AUTO_FALLBACK_ENABLED = booleanPreferencesKey("auto_fallback_enabled")
        val AUTO_CONNECT_MAX_ATTEMPTS = intPreferencesKey("auto_connect_max_attempts")
        val MIN_ACCEPTABLE_QUALITY = intPreferencesKey("min_acceptable_quality")
        val MAX_TEST_RESULT_AGE_HOURS = intPreferencesKey("max_test_result_age_hours")
        val PREFERRED_PROTOCOL = stringPreferencesKey("preferred_protocol")
        val PREFERRED_COUNTRIES = stringPreferencesKey("preferred_countries")
        val EXCLUDED_COUNTRIES = stringPreferencesKey("excluded_countries")
        val ALLOW_SWITCH_ACTIVE = booleanPreferencesKey("allow_switch_from_active_server")
        val WEIGHT_LATENCY = intPreferencesKey("weight_latency")
        val WEIGHT_DOWNLOAD = intPreferencesKey("weight_download")
        val WEIGHT_PACKET_LOSS = intPreferencesKey("weight_packet_loss")
        val WEIGHT_STABILITY = intPreferencesKey("weight_stability")
        val WEIGHT_UPLOAD = intPreferencesKey("weight_upload")
        val REDUCE_ANIMATIONS = booleanPreferencesKey("reduce_animations")
        val USE_ALL_REPOSITORIES = booleanPreferencesKey("use_all_repositories")
        val SELECTED_BUILT_IN_REPOS = stringPreferencesKey("selected_built_in_repos")
        val SEEDED_BUILT_IN_GROUPS = stringPreferencesKey("seeded_built_in_groups")
        val GITHUB_MIRROR_BASE_URL = stringPreferencesKey("github_mirror_base_url")
    }

    val settingsFlow: Flow<UserSettings> = dataStore.data.map { prefs ->
        val deviceDefaultConcurrency = this.deviceDefaultConcurrency
        val rawMirror = prefs[Keys.TELEGRAM_MIRROR_BASE_URL]
        val normalizedMirror = rawMirror?.let { TelegramHtmlParser.normalizeMirrorBaseUrl(it) }
            ?: TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL
        val baselineUrls = parseBaselineUrls(prefs[Keys.BASELINE_PROBE_URLS])
        val splitMode = prefs[Keys.SPLIT_TUNNEL_MODE]?.let {
            runCatching { SplitTunnelMode.valueOf(it) }.getOrNull()
        } ?: SplitTunnelMode.DISABLED
        val splitPkgs = prefs[Keys.SPLIT_TUNNEL_PACKAGES]
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        val preferredProto = prefs[Keys.PREFERRED_PROTOCOL]?.let {
            runCatching { ProxyProtocol.valueOf(it) }.getOrNull()
        }
        val legacySeeded = prefs[Keys.BUILT_IN_SOURCES_SEEDED] ?: false
        val seededGroupsRaw = prefs[Keys.SEEDED_BUILT_IN_GROUPS]
        val seededGroups = if (seededGroupsRaw != null) {
            parseCommaSet(seededGroupsRaw)
        } else if (legacySeeded) {
            LEGACY_BUILT_IN_GROUPS
        } else {
            emptySet()
        }
        val rawSelectedRepos = prefs[Keys.SELECTED_BUILT_IN_REPOS]
        val selectedRepos = if (rawSelectedRepos == null) {
            UserSettings.DEFAULT_SELECTED_BUILT_IN_REPOS
        } else {
            parseRepoKeySet(rawSelectedRepos)
        }
        val githubMirror = normalizeGithubMirrorBaseUrl(prefs[Keys.GITHUB_MIRROR_BASE_URL]) ?: ""

        UserSettings(
            language = AppLanguage.fromTag(prefs[Keys.LANGUAGE]),
            numeralsMode = prefs[Keys.NUMERALS_MODE]?.let {
                runCatching { NumeralsMode.valueOf(it) }.getOrNull()
            } ?: NumeralsMode.AUTO,
            calendarMode = prefs[Keys.CALENDAR_MODE]?.let {
                runCatching { CalendarMode.valueOf(it) }.getOrNull()
            } ?: CalendarMode.AUTO,
            themeMode = prefs[Keys.THEME_MODE]?.let {
                runCatching { ThemeMode.valueOf(it) }.getOrNull()
            } ?: ThemeMode.SYSTEM,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            testConcurrency = (prefs[Keys.TEST_CONCURRENCY] ?: deviceDefaultConcurrency)
                .coerceIn(ConcurrencyPolicy.MIN_CONCURRENCY, ConcurrencyPolicy.MAX_CONCURRENCY),
            testTimeoutMs = (prefs[Keys.TEST_TIMEOUT_MS] ?: 5_500).coerceIn(2_000, 15_000),
            speedTestTopN = (prefs[Keys.SPEED_TEST_TOP_N] ?: 5).coerceIn(0, 25),
            skipSpeedTestOnMetered = prefs[Keys.SKIP_SPEED_ON_METERED] ?: true,
            autoUpdateEnabled = prefs[Keys.AUTO_UPDATE_ENABLED] ?: true,
            autoUpdateIntervalMinutes = (prefs[Keys.AUTO_UPDATE_INTERVAL_MIN] ?: 30).coerceIn(15, 720),
            autoRemoveFailureThreshold = (prefs[Keys.AUTO_REMOVE_FAILURES] ?: 5).coerceIn(1, 50),
            baselineProbeUrls = baselineUrls,
            telegramMirrorBaseUrl = normalizedMirror,
            primaryDns = prefs[Keys.PRIMARY_DNS] ?: "1.1.1.1",
            fallbackDns = prefs[Keys.FALLBACK_DNS] ?: "8.8.8.8",
            enableIpv6 = prefs[Keys.ENABLE_IPV6] ?: false,
            dnsLeakPrevention = prefs[Keys.DNS_LEAK_PREVENTION] ?: true,
            enableTlsFragment = prefs[Keys.ENABLE_TLS_FRAGMENT] ?: false,
            killSwitchEnabled = prefs[Keys.KILL_SWITCH_ENABLED] ?: false,
            autoSwitchEnabled = prefs[Keys.AUTO_SWITCH_ENABLED] ?: true,
            splitTunnelMode = splitMode,
            splitTunnelPackages = splitPkgs,
            activeConfigId = prefs[Keys.ACTIVE_CONFIG_ID],
            lastRequestedVpnRunning = prefs[Keys.LAST_REQUESTED_VPN_RUNNING] ?: false,
            loggingEnabled = prefs[Keys.LOGGING_ENABLED] ?: true,
            builtInSourcesSeeded = legacySeeded,
            autoSyncOnLaunch = prefs[Keys.AUTO_SYNC_ON_LAUNCH] ?: true,
            autoTestNewOnLaunch = prefs[Keys.AUTO_TEST_NEW_ON_LAUNCH] ?: true,
            autoTestUntestedOnNextSync = prefs[Keys.AUTO_TEST_UNTESTED_PENDING] ?: true,
            syncNotificationsEnabled = prefs[Keys.SYNC_NOTIFICATIONS_ENABLED] ?: false,
            syncRetryOnNetworkReturn = prefs[Keys.SYNC_RETRY_ON_NETWORK] ?: true,
            autoConnectConsentAccepted = prefs[Keys.AUTO_CONNECT_CONSENT_ACCEPTED] ?: false,
            autoConnectEnabled = prefs[Keys.AUTO_CONNECT_ENABLED] ?: true,
            autoSelectBestEnabled = prefs[Keys.AUTO_SELECT_BEST_ENABLED] ?: true,
            autoConnectAfterStartup = prefs[Keys.AUTO_CONNECT_AFTER_STARTUP] ?: true,
            autoFallbackEnabled = prefs[Keys.AUTO_FALLBACK_ENABLED] ?: true,
            autoConnectMaxAttempts = (prefs[Keys.AUTO_CONNECT_MAX_ATTEMPTS] ?: 3).coerceIn(1, 5),
            minAcceptableQuality = (prefs[Keys.MIN_ACCEPTABLE_QUALITY] ?: 40).coerceIn(0, 95),
            maxTestResultAgeHours = (prefs[Keys.MAX_TEST_RESULT_AGE_HOURS] ?: 24).coerceIn(1, 168),
            preferredProtocol = preferredProto,
            preferredCountries = parseCountrySet(prefs[Keys.PREFERRED_COUNTRIES]),
            excludedCountries = parseCountrySet(prefs[Keys.EXCLUDED_COUNTRIES]),
            allowSwitchFromActiveServer = prefs[Keys.ALLOW_SWITCH_ACTIVE] ?: false,
            weightLatency = (prefs[Keys.WEIGHT_LATENCY] ?: 30).coerceIn(0, 100),
            weightDownload = (prefs[Keys.WEIGHT_DOWNLOAD] ?: 25).coerceIn(0, 100),
            weightPacketLoss = (prefs[Keys.WEIGHT_PACKET_LOSS] ?: 20).coerceIn(0, 100),
            weightStability = (prefs[Keys.WEIGHT_STABILITY] ?: 15).coerceIn(0, 100),
            weightUpload = (prefs[Keys.WEIGHT_UPLOAD] ?: 10).coerceIn(0, 100),
            reduceAnimations = prefs[Keys.REDUCE_ANIMATIONS] ?: false,
            useAllRepositories = prefs[Keys.USE_ALL_REPOSITORIES] ?: true,
            selectedBuiltInRepos = selectedRepos,
            seededBuiltInGroups = seededGroups,
            githubMirrorBaseUrl = githubMirror
        )
    }

    suspend fun getCurrentSettings(): UserSettings = settingsFlow.first()

    suspend fun getTelegramMirrorBaseUrl(): String = getCurrentSettings().telegramMirrorBaseUrl

    suspend fun setBuiltInSourcesSeeded(seeded: Boolean) {
        dataStore.edit { it[Keys.BUILT_IN_SOURCES_SEEDED] = seeded }
    }

    suspend fun setUseAllRepositories(useAll: Boolean) {
        dataStore.edit { it[Keys.USE_ALL_REPOSITORIES] = useAll }
    }

    suspend fun setSelectedBuiltInRepositories(keys: Set<String>) {
        val validKeys = keys.map { it.trim().lowercase() }
            .filter { it in UserSettings.DEFAULT_SELECTED_BUILT_IN_REPOS }
            .sorted()
        dataStore.edit { it[Keys.SELECTED_BUILT_IN_REPOS] = validKeys.joinToString(",") }
    }

    suspend fun setBuiltInRepositorySelected(repoKey: String, selected: Boolean) {
        val normalizedKey = repoKey.trim().lowercase()
        if (normalizedKey !in UserSettings.DEFAULT_SELECTED_BUILT_IN_REPOS) return
        dataStore.edit { prefs ->
            val current = prefs[Keys.SELECTED_BUILT_IN_REPOS]
                ?.let { parseRepoKeySet(it) }
                ?: UserSettings.DEFAULT_SELECTED_BUILT_IN_REPOS
            val updated = if (selected) current + normalizedKey else current - normalizedKey
            prefs[Keys.SELECTED_BUILT_IN_REPOS] = updated.sorted().joinToString(",")
        }
    }

    suspend fun markBuiltInGroupsSeeded(groups: Set<String>) {
        val cleaned = groups.map { it.trim() }.filter { it.isNotEmpty() }.sorted()
        dataStore.edit {
            it[Keys.SEEDED_BUILT_IN_GROUPS] = cleaned.joinToString(",")
            it[Keys.BUILT_IN_SOURCES_SEEDED] = true
        }
    }

    suspend fun setGithubMirrorBaseUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            dataStore.edit { it.remove(Keys.GITHUB_MIRROR_BASE_URL) }
            return true
        }
        val normalized = normalizeGithubMirrorBaseUrl(trimmed) ?: return false
        dataStore.edit { it[Keys.GITHUB_MIRROR_BASE_URL] = normalized }
        return true
    }

    suspend fun setLanguage(language: AppLanguage) {
        dataStore.edit { it[Keys.LANGUAGE] = language.languageTag }
    }

    suspend fun setNumeralsMode(mode: NumeralsMode) {
        dataStore.edit { it[Keys.NUMERALS_MODE] = mode.name }
    }

    suspend fun setCalendarMode(mode: CalendarMode) {
        dataStore.edit { it[Keys.CALENDAR_MODE] = mode.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setReduceAnimations(enabled: Boolean) {
        dataStore.edit { it[Keys.REDUCE_ANIMATIONS] = enabled }
    }

    suspend fun setTestConcurrency(concurrency: Int) {
        dataStore.edit {
            it[Keys.TEST_CONCURRENCY] = concurrency.coerceIn(
                ConcurrencyPolicy.MIN_CONCURRENCY,
                ConcurrencyPolicy.MAX_CONCURRENCY
            )
        }
    }

    suspend fun setTestTimeoutMs(timeoutMs: Int) {
        dataStore.edit { it[Keys.TEST_TIMEOUT_MS] = timeoutMs.coerceIn(2_000, 15_000) }
    }

    suspend fun setSpeedTestTopN(topN: Int) {
        dataStore.edit { it[Keys.SPEED_TEST_TOP_N] = topN.coerceIn(0, 25) }
    }

    suspend fun setSkipSpeedTestOnMetered(skip: Boolean) {
        dataStore.edit { it[Keys.SKIP_SPEED_ON_METERED] = skip }
    }

    suspend fun setAutoUpdateSettings(enabled: Boolean, intervalMinutes: Int) {
        dataStore.edit {
            it[Keys.AUTO_UPDATE_ENABLED] = enabled
            it[Keys.AUTO_UPDATE_INTERVAL_MIN] = intervalMinutes.coerceIn(15, 720)
        }
    }

    suspend fun setAutomationPreferences(
        autoSyncOnLaunch: Boolean,
        autoTestNewOnLaunch: Boolean,
        autoTestUntestedOnNextSync: Boolean,
        syncNotificationsEnabled: Boolean,
        syncRetryOnNetworkReturn: Boolean
    ) {
        dataStore.edit {
            it[Keys.AUTO_SYNC_ON_LAUNCH] = autoSyncOnLaunch
            it[Keys.AUTO_TEST_NEW_ON_LAUNCH] = autoTestNewOnLaunch
            it[Keys.AUTO_TEST_UNTESTED_PENDING] = autoTestUntestedOnNextSync
            it[Keys.SYNC_NOTIFICATIONS_ENABLED] = syncNotificationsEnabled
            it[Keys.SYNC_RETRY_ON_NETWORK] = syncRetryOnNetworkReturn
        }
    }

    suspend fun markUntestedBacklogConsumed() {
        dataStore.edit { it[Keys.AUTO_TEST_UNTESTED_PENDING] = false }
    }

    suspend fun setAutoConnectConsentAccepted(accepted: Boolean) {
        dataStore.edit { it[Keys.AUTO_CONNECT_CONSENT_ACCEPTED] = accepted }
    }

    suspend fun setAutoConnectSettings(
        autoConnectEnabled: Boolean,
        autoSelectBestEnabled: Boolean,
        autoConnectAfterStartup: Boolean,
        autoFallbackEnabled: Boolean,
        maxAttempts: Int,
        minQuality: Int,
        maxAgeHours: Int,
        allowSwitchFromActiveServer: Boolean
    ) {
        dataStore.edit {
            it[Keys.AUTO_CONNECT_ENABLED] = autoConnectEnabled
            it[Keys.AUTO_SELECT_BEST_ENABLED] = autoSelectBestEnabled
            it[Keys.AUTO_CONNECT_AFTER_STARTUP] = autoConnectAfterStartup
            it[Keys.AUTO_FALLBACK_ENABLED] = autoFallbackEnabled
            it[Keys.AUTO_CONNECT_MAX_ATTEMPTS] = maxAttempts.coerceIn(1, 5)
            it[Keys.MIN_ACCEPTABLE_QUALITY] = minQuality.coerceIn(0, 95)
            it[Keys.MAX_TEST_RESULT_AGE_HOURS] = maxAgeHours.coerceIn(1, 168)
            it[Keys.ALLOW_SWITCH_ACTIVE] = allowSwitchFromActiveServer
        }
    }

    suspend fun setAutoConnectFilters(
        preferredProtocol: ProxyProtocol?,
        preferredCountries: Set<String>,
        excludedCountries: Set<String>
    ) {
        dataStore.edit { prefs ->
            if (preferredProtocol != null) {
                prefs[Keys.PREFERRED_PROTOCOL] = preferredProtocol.name
            } else {
                prefs.remove(Keys.PREFERRED_PROTOCOL)
            }
            prefs[Keys.PREFERRED_COUNTRIES] = preferredCountries.map { it.uppercase() }.sorted().joinToString(",")
            prefs[Keys.EXCLUDED_COUNTRIES] = excludedCountries.map { it.uppercase() }.sorted().joinToString(",")
        }
    }

    suspend fun setScoringWeights(
        latency: Int,
        download: Int,
        packetLoss: Int,
        stability: Int,
        upload: Int
    ) {
        dataStore.edit {
            it[Keys.WEIGHT_LATENCY] = latency.coerceIn(0, 100)
            it[Keys.WEIGHT_DOWNLOAD] = download.coerceIn(0, 100)
            it[Keys.WEIGHT_PACKET_LOSS] = packetLoss.coerceIn(0, 100)
            it[Keys.WEIGHT_STABILITY] = stability.coerceIn(0, 100)
            it[Keys.WEIGHT_UPLOAD] = upload.coerceIn(0, 100)
        }
    }

    suspend fun setAutoRemoveFailureThreshold(threshold: Int) {
        dataStore.edit {
            it[Keys.AUTO_REMOVE_FAILURES] = threshold.coerceIn(1, 50)
        }
    }

    suspend fun setBaselineProbeUrls(urls: List<String>) {
        val sanitized = sanitizeBaselineUrls(urls)
        dataStore.edit { prefs ->
            if (sanitized.isEmpty()) {
                prefs.remove(Keys.BASELINE_PROBE_URLS)
            } else {
                prefs[Keys.BASELINE_PROBE_URLS] = sanitized.joinToString("\n")
            }
        }
    }

    suspend fun setTelegramMirrorBaseUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            dataStore.edit {
                it[Keys.TELEGRAM_MIRROR_BASE_URL] = TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL
            }
            return true
        }
        val normalized = TelegramHtmlParser.normalizeMirrorBaseUrl(trimmed) ?: return false
        dataStore.edit {
            it[Keys.TELEGRAM_MIRROR_BASE_URL] = normalized
        }
        return true
    }

    suspend fun setDnsSettings(primary: String, fallback: String, enableIpv6: Boolean, leakPrevention: Boolean) {
        dataStore.edit {
            it[Keys.PRIMARY_DNS] = primary.trim().ifEmpty { "1.1.1.1" }
            it[Keys.FALLBACK_DNS] = fallback.trim().ifEmpty { "8.8.8.8" }
            it[Keys.ENABLE_IPV6] = enableIpv6
            it[Keys.DNS_LEAK_PREVENTION] = leakPrevention
        }
    }

    suspend fun setTlsFragmentEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ENABLE_TLS_FRAGMENT] = enabled }
    }

    suspend fun setKillSwitchEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.KILL_SWITCH_ENABLED] = enabled }
    }

    suspend fun setAutoSwitchEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_SWITCH_ENABLED] = enabled }
    }

    suspend fun setSplitTunnelConfig(mode: SplitTunnelMode, packages: Set<String>) {
        dataStore.edit { prefs ->
            prefs[Keys.SPLIT_TUNNEL_MODE] = mode.name
            prefs[Keys.SPLIT_TUNNEL_PACKAGES] = packages
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .joinToString("\n")
        }
    }

    suspend fun setActiveVpnSession(activeConfigId: Long?, running: Boolean) {
        dataStore.edit { prefs ->
            if (activeConfigId != null) {
                prefs[Keys.ACTIVE_CONFIG_ID] = activeConfigId
            } else {
                prefs.remove(Keys.ACTIVE_CONFIG_ID)
            }
            prefs[Keys.LAST_REQUESTED_VPN_RUNNING] = running
        }
    }

    companion object {
        private val LEGACY_BUILT_IN_GROUPS = setOf("TGProto", "Barry-far V2ray Config")

        fun sanitizeBaselineUrls(rawUrls: List<String>): List<String> {
            return rawUrls
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .filter { candidate ->
                    val parsed = candidate.toHttpUrlOrNull() ?: return@filter false
                    parsed.scheme == "https" ||
                        (parsed.scheme == "http" && RedirectLimitInterceptor.isLoopbackHost(parsed.host))
                }
                .distinct()
        }

        fun normalizeGithubMirrorBaseUrl(rawUrl: String?): String? {
            if (rawUrl.isNullOrBlank()) return null
            val trimmed = rawUrl.trim()
            val withScheme = if ("://" !in trimmed) "https://$trimmed" else trimmed
            val parsed = withScheme.toHttpUrlOrNull() ?: return null
            if (parsed.scheme != "https" &&
                !(parsed.scheme == "http" && RedirectLimitInterceptor.isLoopbackHost(parsed.host))
            ) {
                return null
            }
            return parsed.toString().trimEnd('/')
        }

        private fun parseBaselineUrls(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return UserSettings.DEFAULT_BASELINE_PROBE_URLS
            val parsed = sanitizeBaselineUrls(raw.lines())
            return parsed.ifEmpty { UserSettings.DEFAULT_BASELINE_PROBE_URLS }
        }

        private fun parseCountrySet(raw: String?): Set<String> {
            if (raw.isNullOrBlank()) return emptySet()
            return raw.split(',')
                .map { it.trim().uppercase() }
                .filter { it.length == 2 }
                .toSet()
        }

        private fun parseCommaSet(raw: String?): Set<String> {
            if (raw.isNullOrBlank()) return emptySet()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }

        private fun parseRepoKeySet(raw: String): Set<String> {
            if (raw.isBlank()) return emptySet()
            return raw.split(',')
                .map { it.trim().lowercase() }
                .filter { it in UserSettings.DEFAULT_SELECTED_BUILT_IN_REPOS }
                .toSet()
        }
    }
}

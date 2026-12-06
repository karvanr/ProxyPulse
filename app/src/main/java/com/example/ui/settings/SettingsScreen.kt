package com.example.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.CalendarMode
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.core.proxy.SplitTunnelMode
import com.example.data.preferences.ThemeMode
import com.example.domain.model.ProxyProtocol
import com.example.domain.testing.ConcurrencyPolicy
import com.example.ui.theme.LocalPulseColors
import kotlin.math.roundToInt

@Composable
fun SettingsRouteScreen(
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val isLoadingApps by viewModel.isLoadingApps.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()
    val diagnosticReport by viewModel.diagnosticReport.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var notificationsGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }

    LaunchedEffect(feedback) {
        val fb = feedback ?: return@LaunchedEffect
        val lang = uiState.settings.language
        val num = uiState.settings.numeralsMode
        val msg = when (fb) {
            is SettingsFeedback.ClearedFailedConfigs -> context.getString(
                R.string.settings_fb_cleared_failed,
                NumberFormatter.formatInteger(fb.count.toLong(), lang, num)
            )
            is SettingsFeedback.ClearedTestHistory -> context.getString(
                R.string.settings_fb_cleared_history,
                NumberFormatter.formatInteger(fb.count.toLong(), lang, num)
            )
            SettingsFeedback.ClearedCache -> context.getString(R.string.settings_fb_cleared_cache)
            SettingsFeedback.ClearedTombstones -> context.getString(R.string.settings_fb_cleared_tombstones)
            SettingsFeedback.ClearedDiagnostics -> context.getString(R.string.settings_fb_cleared_diagnostics)
            SettingsFeedback.DiagnosticsExportFailed -> context.getString(R.string.settings_diagnostics_export_failed)
            SettingsFeedback.SettingsSaved -> context.getString(R.string.settings_fb_saved)
            SettingsFeedback.RoutingReconnectApplied -> context.getString(R.string.widget_action_reconnect)
            SettingsFeedback.InvalidTelegramMirrorUrl -> context.getString(R.string.settings_fb_invalid_mirror)
        }
        snackbarHostState.showSnackbar(msg)
        viewModel.clearFeedback()
    }

    SettingsScreen(
        uiState = uiState,
        installedApps = installedApps,
        isLoadingApps = isLoadingApps,
        notificationsGranted = notificationsGranted,
        snackbarHostState = snackbarHostState,
        onRequestNotificationPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onOpenSystemNotificationSettings = {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                }
            }
            runCatching { context.startActivity(intent) }
        },
        onSetLanguage = viewModel::setLanguage,
        onSetNumerals = viewModel::setNumeralsMode,
        onSetCalendar = viewModel::setCalendarMode,
        onSetTheme = viewModel::setThemeMode,
        onSetDynamicColor = viewModel::setDynamicColor,
        onSetKillSwitch = viewModel::setKillSwitchEnabled,
        onSetAutoSwitch = viewModel::setAutoSwitchEnabled,
        onSetTlsFragment = viewModel::setTlsFragmentEnabled,
        onSaveDns = viewModel::saveDnsSettings,
        onLoadInstalledApps = viewModel::loadInstalledAppsIfNeeded,
        onSaveSplitTunnel = viewModel::saveSplitTunnelConfig,
        onReconnectToApplyRouting = viewModel::reconnectToApplyRouting,
        onSetAutoUpdate = viewModel::setAutoUpdateSettings,
        onSetConcurrency = viewModel::setTestConcurrency,
        onSetTestTimeoutMs = viewModel::setTestTimeoutMs,
        onSetAutomationPreferences = viewModel::setAutomationPreferences,
        onSetAutoConnectSettings = viewModel::setAutoConnectSettings,
        onSetAutoConnectFilters = viewModel::setAutoConnectFilters,
        onSetScoringWeights = viewModel::setScoringWeights,
        onResetAutoConnectConsent = viewModel::resetAutoConnectConsent,
        onSetSpeedTestTopN = viewModel::setSpeedTestTopN,
        onSetSkipMetered = viewModel::setSkipSpeedTestOnMetered,
        onSetAutoRemoveThreshold = viewModel::setAutoRemoveFailureThreshold,
        onSaveTelegramMirror = viewModel::saveTelegramMirrorBaseUrl,
        onSaveBaselineUrls = viewModel::saveBaselineProbeUrls,
        onClearDeadConfigs = viewModel::clearDeadConfigs,
        onClearTestHistory = viewModel::clearTestHistory,
        onClearCache = viewModel::clearSingBoxCache,
        onClearTombstones = viewModel::clearTombstones,
        diagnosticReport = diagnosticReport,
        onRefreshDiagnostics = viewModel::refreshDiagnosticReport,
        onShareDiagnostics = {
            viewModel.shareDiagnostics { intent ->
                runCatching {
                    context.startActivity(
                        Intent.createChooser(intent, context.getString(R.string.settings_diagnostics_export))
                    )
                }
            }
        },
        onClearDiagnostics = viewModel::clearDiagnostics
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    installedApps: List<InstalledAppEntry>,
    notificationsGranted: Boolean,
    snackbarHostState: SnackbarHostState,
    onRequestNotificationPermission: () -> Unit,
    onOpenSystemNotificationSettings: () -> Unit,
    onSetLanguage: (AppLanguage) -> Unit,
    onSetNumerals: (NumeralsMode) -> Unit,
    onSetCalendar: (CalendarMode) -> Unit,
    onSetTheme: (ThemeMode) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
    onSetKillSwitch: (Boolean) -> Unit,
    onSetAutoSwitch: (Boolean) -> Unit,
    onSaveDns: (String, String, Boolean, Boolean) -> Unit,
    onLoadInstalledApps: () -> Unit,
    onSaveSplitTunnel: (SplitTunnelMode, Set<String>) -> Unit,
    onSetAutoUpdate: (Boolean, Int) -> Unit,
    onSetConcurrency: (Int) -> Unit,
    onSetSpeedTestTopN: (Int) -> Unit,
    onSetSkipMetered: (Boolean) -> Unit,
    onSetAutoRemoveThreshold: (Int) -> Unit,
    onSaveTelegramMirror: (String) -> Unit,
    onSaveBaselineUrls: (String) -> Unit,
    onClearDeadConfigs: () -> Unit,
    onClearTestHistory: () -> Unit,
    onClearCache: () -> Unit,
    onClearTombstones: () -> Unit,
    modifier: Modifier = Modifier,
    isLoadingApps: Boolean = false,
    onSetTlsFragment: (Boolean) -> Unit = {},
    onReconnectToApplyRouting: () -> Unit = {},
    onSetTestTimeoutMs: (Int) -> Unit = {},
    onSetAutomationPreferences: (Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onSetAutoConnectSettings: (Boolean, Boolean, Boolean, Boolean, Int, Int, Int, Boolean) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onSetAutoConnectFilters: (ProxyProtocol?, Set<String>, Set<String>) -> Unit = { _, _, _ -> },
    onSetScoringWeights: (Int, Int, Int, Int, Int) -> Unit = { _, _, _, _, _ -> },
    onResetAutoConnectConsent: () -> Unit = {},
    diagnosticReport: String = "",
    onRefreshDiagnostics: () -> Unit = {},
    onShareDiagnostics: () -> Unit = {},
    onClearDiagnostics: () -> Unit = {}
) {
    val settings = uiState.settings
    val language = settings.language
    val numerals = settings.numeralsMode

    var showLanguageDialog by remember { mutableStateOf(false) }
    var showNumeralsDialog by remember { mutableStateOf(false) }
    var showCalendarDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showDnsDialog by remember { mutableStateOf(false) }
    var showSplitTunnelDialog by remember { mutableStateOf(false) }
    var showMirrorDialog by remember { mutableStateOf(false) }
    var showBaselineUrlsDialog by remember { mutableStateOf(false) }
    var showAutoConnectFiltersDialog by remember { mutableStateOf(false) }
    var showWeightsDialog by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .testTag("settings_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                // 1. Language & Appearance
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Language,
                        title = stringResource(R.string.settings_sec_appearance)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.settings_language),
                            subtitle = stringResource(settings.language.nativeNameRes),
                            onClick = { showLanguageDialog = true },
                            testTag = "settings_language_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_numerals),
                            subtitle = when (settings.numeralsMode) {
                                NumeralsMode.AUTO -> stringResource(R.string.settings_numerals_auto)
                                NumeralsMode.WESTERN -> stringResource(R.string.settings_numerals_western)
                                NumeralsMode.LOCAL -> stringResource(R.string.settings_numerals_local)
                            },
                            onClick = { showNumeralsDialog = true }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_calendar),
                            subtitle = when (settings.calendarMode) {
                                CalendarMode.AUTO -> stringResource(R.string.settings_calendar_auto)
                                CalendarMode.JALALI -> stringResource(R.string.settings_calendar_jalali)
                                CalendarMode.GREGORIAN -> stringResource(R.string.settings_calendar_gregorian)
                            },
                            onClick = { showCalendarDialog = true }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_theme),
                            subtitle = when (settings.themeMode) {
                                ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
                                ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                                ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                            },
                            onClick = { showThemeDialog = true },
                            testTag = "settings_theme_row"
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SettingsSwitchRow(
                                title = stringResource(R.string.settings_dynamic_color),
                                subtitle = stringResource(R.string.settings_dynamic_color_desc),
                                checked = settings.dynamicColor,
                                onCheckedChange = onSetDynamicColor,
                                testTag = "settings_dynamic_color_toggle"
                            )
                        }
                    }
                }

                // 2. Startup & Automation (Phase 7 Task 5)
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Sync,
                        title = stringResource(R.string.settings_sec_startup_automation)
                    ) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_sync_launch),
                            subtitle = stringResource(R.string.settings_auto_sync_launch_desc),
                            checked = settings.autoSyncOnLaunch,
                            onCheckedChange = {
                                onSetAutomationPreferences(
                                    it,
                                    settings.autoTestNewOnLaunch,
                                    settings.autoTestUntestedOnNextSync,
                                    settings.syncNotificationsEnabled,
                                    settings.syncRetryOnNetworkReturn
                                )
                            },
                            testTag = "settings_auto_sync_launch_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_test_launch),
                            subtitle = stringResource(R.string.settings_auto_test_launch_desc),
                            checked = settings.autoTestNewOnLaunch,
                            onCheckedChange = {
                                onSetAutomationPreferences(
                                    settings.autoSyncOnLaunch,
                                    it,
                                    settings.autoTestUntestedOnNextSync,
                                    settings.syncNotificationsEnabled,
                                    settings.syncRetryOnNetworkReturn
                                )
                            },
                            testTag = "settings_auto_test_launch_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_test_backlog),
                            subtitle = stringResource(R.string.settings_auto_test_backlog_desc),
                            checked = settings.autoTestUntestedOnNextSync,
                            onCheckedChange = {
                                onSetAutomationPreferences(
                                    settings.autoSyncOnLaunch,
                                    settings.autoTestNewOnLaunch,
                                    it,
                                    settings.syncNotificationsEnabled,
                                    settings.syncRetryOnNetworkReturn
                                )
                            },
                            testTag = "settings_auto_test_backlog_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_sync_retry_network),
                            subtitle = stringResource(R.string.settings_sync_retry_network_desc),
                            checked = settings.syncRetryOnNetworkReturn,
                            onCheckedChange = {
                                onSetAutomationPreferences(
                                    settings.autoSyncOnLaunch,
                                    settings.autoTestNewOnLaunch,
                                    settings.autoTestUntestedOnNextSync,
                                    settings.syncNotificationsEnabled,
                                    it
                                )
                            },
                            testTag = "settings_sync_retry_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_sync_notifications),
                            subtitle = stringResource(R.string.settings_sync_notifications_desc),
                            checked = settings.syncNotificationsEnabled,
                            onCheckedChange = {
                                onSetAutomationPreferences(
                                    settings.autoSyncOnLaunch,
                                    settings.autoTestNewOnLaunch,
                                    settings.autoTestUntestedOnNextSync,
                                    it,
                                    settings.syncRetryOnNetworkReturn
                                )
                            },
                            testTag = "settings_sync_notif_toggle"
                        )
                    }
                }

                // 3. Auto Connect & Best Server (Phase 7 Task 15)
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(R.string.settings_sec_auto_connect)
                    ) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_connect_enabled),
                            subtitle = stringResource(R.string.settings_auto_connect_enabled_desc),
                            checked = settings.autoConnectEnabled,
                            onCheckedChange = {
                                onSetAutoConnectSettings(
                                    it,
                                    settings.autoSelectBestEnabled,
                                    settings.autoConnectAfterStartup,
                                    settings.autoFallbackEnabled,
                                    settings.autoConnectMaxAttempts,
                                    settings.minAcceptableQuality,
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            },
                            testTag = "settings_auto_connect_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_select_best),
                            subtitle = stringResource(R.string.settings_auto_select_best_desc),
                            checked = settings.autoSelectBestEnabled,
                            onCheckedChange = {
                                onSetAutoConnectSettings(
                                    settings.autoConnectEnabled,
                                    it,
                                    settings.autoConnectAfterStartup,
                                    settings.autoFallbackEnabled,
                                    settings.autoConnectMaxAttempts,
                                    settings.minAcceptableQuality,
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_connect_after_startup),
                            subtitle = stringResource(R.string.settings_auto_connect_after_startup_desc),
                            checked = settings.autoConnectAfterStartup,
                            onCheckedChange = {
                                onSetAutoConnectSettings(
                                    settings.autoConnectEnabled,
                                    settings.autoSelectBestEnabled,
                                    it,
                                    settings.autoFallbackEnabled,
                                    settings.autoConnectMaxAttempts,
                                    settings.minAcceptableQuality,
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_fallback),
                            subtitle = stringResource(R.string.settings_auto_fallback_desc),
                            checked = settings.autoFallbackEnabled,
                            onCheckedChange = {
                                onSetAutoConnectSettings(
                                    settings.autoConnectEnabled,
                                    settings.autoSelectBestEnabled,
                                    settings.autoConnectAfterStartup,
                                    it,
                                    settings.autoConnectMaxAttempts,
                                    settings.minAcceptableQuality,
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SliderRow(
                            title = stringResource(
                                R.string.settings_auto_connect_max_attempts,
                                NumberFormatter.formatInteger(settings.autoConnectMaxAttempts.toLong(), language, numerals)
                            ),
                            value = settings.autoConnectMaxAttempts.toFloat(),
                            valueRange = 1f..5f,
                            steps = 3,
                            onValueChangeFinished = { v ->
                                onSetAutoConnectSettings(
                                    settings.autoConnectEnabled,
                                    settings.autoSelectBestEnabled,
                                    settings.autoConnectAfterStartup,
                                    settings.autoFallbackEnabled,
                                    v.roundToInt(),
                                    settings.minAcceptableQuality,
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SliderRow(
                            title = stringResource(
                                R.string.settings_auto_connect_min_quality,
                                NumberFormatter.formatInteger(settings.minAcceptableQuality.toLong(), language, numerals)
                            ),
                            value = settings.minAcceptableQuality.toFloat(),
                            valueRange = 0f..90f,
                            steps = 8,
                            onValueChangeFinished = { v ->
                                onSetAutoConnectSettings(
                                    settings.autoConnectEnabled,
                                    settings.autoSelectBestEnabled,
                                    settings.autoConnectAfterStartup,
                                    settings.autoFallbackEnabled,
                                    settings.autoConnectMaxAttempts,
                                    v.roundToInt(),
                                    settings.maxTestResultAgeHours,
                                    settings.allowSwitchFromActiveServer
                                )
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_autoconnect_filters_title),
                            subtitle = buildString {
                                append(settings.preferredProtocol?.badgeLabel ?: stringResource(R.string.servers_filter_all_protocols))
                                if (settings.preferredCountries.isNotEmpty()) {
                                    append(" • +${settings.preferredCountries.joinToString(",")}")
                                }
                                if (settings.excludedCountries.isNotEmpty()) {
                                    append(" • -${settings.excludedCountries.joinToString(",")}")
                                }
                            },
                            onClick = { showAutoConnectFiltersDialog = true },
                            testTag = "settings_autoconnect_filters_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_autoconnect_weights_title),
                            subtitle = "${settings.weightLatency}/${settings.weightDownload}/${settings.weightPacketLoss}/${settings.weightStability}/${settings.weightUpload}",
                            onClick = { showWeightsDialog = true },
                            testTag = "settings_autoconnect_weights_row"
                        )
                        if (settings.autoConnectConsentAccepted) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SettingsActionRow(
                                title = stringResource(R.string.settings_autoconnect_reset_consent),
                                subtitle = stringResource(R.string.settings_autoconnect_reset_consent_desc),
                                onClick = onResetAutoConnectConsent
                            )
                        }
                    }
                }

                // 4. VPN Behavior
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Shield,
                        title = stringResource(R.string.settings_sec_vpn)
                    ) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_kill_switch),
                            subtitle = stringResource(R.string.settings_kill_switch_desc),
                            checked = settings.killSwitchEnabled,
                            onCheckedChange = onSetKillSwitch,
                            testTag = "settings_kill_switch_toggle"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_switch),
                            subtitle = stringResource(R.string.settings_auto_switch_desc),
                            checked = settings.autoSwitchEnabled,
                            onCheckedChange = onSetAutoSwitch,
                            testTag = "settings_auto_switch_toggle"
                        )
                        if (uiState.supportsTlsFragment) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SettingsSwitchRow(
                                title = stringResource(R.string.settings_tls_fragment),
                                subtitle = stringResource(R.string.settings_tls_fragment_desc),
                                checked = settings.enableTlsFragment,
                                onCheckedChange = onSetTlsFragment,
                                testTag = "settings_tls_fragment_toggle"
                            )
                        }
                    }
                }

                // 5. DNS & Routing
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Dns,
                        title = stringResource(R.string.settings_sec_dns_routing)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.settings_dns_config),
                            subtitle = "${settings.primaryDns} / ${settings.fallbackDns}",
                            onClick = { showDnsDialog = true },
                            testTag = "settings_dns_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val splitLabel = when (settings.splitTunnelMode) {
                            SplitTunnelMode.DISABLED -> stringResource(R.string.settings_split_disabled)
                            SplitTunnelMode.INCLUDE_ONLY -> {
                                val n = NumberFormatter.formatInteger(settings.splitTunnelPackages.size.toLong(), language, numerals)
                                "${stringResource(R.string.settings_split_include)} (${stringResource(R.string.settings_split_apps_selected, n)})"
                            }
                            SplitTunnelMode.EXCLUDE_SELECTED -> {
                                val n = NumberFormatter.formatInteger(settings.splitTunnelPackages.size.toLong(), language, numerals)
                                "${stringResource(R.string.settings_split_exclude)} (${stringResource(R.string.settings_split_apps_selected, n)})"
                            }
                        }
                        SettingsActionRow(
                            title = stringResource(R.string.settings_split_tunneling),
                            subtitle = splitLabel,
                            onClick = {
                                onLoadInstalledApps()
                                showSplitTunnelDialog = true
                            },
                            testTag = "settings_split_tunnel_row"
                        )
                        if (uiState.routingReconnectRequired) {
                            val pulse = LocalPulseColors.current
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Surface(
                                color = pulse.warningContainer,
                                contentColor = pulse.onWarningContainer,
                                modifier = Modifier.fillMaxWidth().testTag("settings_routing_reconnect_banner")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = stringResource(R.string.settings_routing_reconnect_warning),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = onReconnectToApplyRouting,
                                        colors = ButtonDefaults.textButtonColors(contentColor = pulse.onWarningContainer),
                                        modifier = Modifier.testTag("settings_routing_reconnect_button")
                                    ) {
                                        Text(stringResource(R.string.settings_routing_reconnect_button), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. Testing & Background Sync
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Sync,
                        title = stringResource(R.string.settings_sec_testing_sync)
                    ) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_update),
                            subtitle = stringResource(R.string.settings_auto_update_desc),
                            checked = settings.autoUpdateEnabled,
                            onCheckedChange = { onSetAutoUpdate(it, settings.autoUpdateIntervalMinutes) }
                        )
                        if (settings.autoUpdateEnabled) {
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_update_interval),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(15, 30, 60, 120, 360).forEach { minutes ->
                                        val mLabel = NumberFormatter.formatInteger(minutes.toLong(), language, numerals)
                                        FilterChip(
                                            selected = settings.autoUpdateIntervalMinutes == minutes,
                                            onClick = { onSetAutoUpdate(true, minutes) },
                                            label = { Text(stringResource(R.string.settings_interval_minutes, mLabel)) }
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SliderRow(
                            title = stringResource(
                                R.string.settings_test_concurrency,
                                NumberFormatter.formatInteger(settings.testConcurrency.toLong(), language, numerals)
                            ),
                            value = settings.testConcurrency.toFloat(),
                            valueRange = ConcurrencyPolicy.MIN_CONCURRENCY.toFloat()..ConcurrencyPolicy.MAX_CONCURRENCY.toFloat(),
                            steps = (ConcurrencyPolicy.MAX_CONCURRENCY - ConcurrencyPolicy.MIN_CONCURRENCY - 1).coerceAtLeast(0),
                            onValueChangeFinished = { onSetConcurrency(it.roundToInt()) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val timeoutSec = NumberFormatter.formatDecimal(settings.testTimeoutMs / 1000.0, 1, language, numerals)
                        SliderRow(
                            title = stringResource(R.string.settings_test_timeout_sec, timeoutSec),
                            value = settings.testTimeoutMs.toFloat(),
                            valueRange = 2_000f..15_000f,
                            steps = 12,
                            onValueChangeFinished = { onSetTestTimeoutMs(it.roundToInt()) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SliderRow(
                            title = stringResource(
                                R.string.settings_speed_top_n,
                                NumberFormatter.formatInteger(settings.speedTestTopN.toLong(), language, numerals)
                            ),
                            value = settings.speedTestTopN.toFloat(),
                            valueRange = 0f..25f,
                            steps = 24,
                            onValueChangeFinished = { onSetSpeedTestTopN(it.roundToInt()) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_skip_metered),
                            subtitle = stringResource(R.string.settings_skip_metered_desc),
                            checked = settings.skipSpeedTestOnMetered,
                            onCheckedChange = onSetSkipMetered
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SliderRow(
                            title = stringResource(
                                R.string.settings_auto_remove_threshold,
                                NumberFormatter.formatInteger(settings.autoRemoveFailureThreshold.toLong(), language, numerals)
                            ),
                            value = settings.autoRemoveFailureThreshold.toFloat(),
                            valueRange = 1f..25f,
                            steps = 23,
                            onValueChangeFinished = { onSetAutoRemoveThreshold(it.roundToInt()) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_telegram_mirror),
                            subtitle = settings.telegramMirrorBaseUrl,
                            onClick = { showMirrorDialog = true }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_baseline_urls),
                            subtitle = settings.baselineProbeUrls.joinToString(", "),
                            onClick = { showBaselineUrlsDialog = true }
                        )
                    }
                }

                // 7. Notifications
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Notifications,
                        title = stringResource(R.string.settings_sec_notifications)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_notifications_permission),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (notificationsGranted) {
                                    stringResource(R.string.settings_notifications_granted)
                                } else {
                                    stringResource(R.string.settings_notifications_denied)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    OutlinedButton(onClick = onRequestNotificationPermission) {
                                        Text(stringResource(R.string.settings_notifications_grant_btn))
                                    }
                                }
                                OutlinedButton(onClick = onOpenSystemNotificationSettings) {
                                    Text(stringResource(R.string.settings_notifications_open_system))
                                }
                            }
                        }
                    }
                }

                // 8. Data & Cache Management
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.CleaningServices,
                        title = stringResource(R.string.settings_sec_data_cache)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.settings_clear_failed),
                            subtitle = stringResource(
                                R.string.settings_clear_failed_desc,
                                NumberFormatter.formatInteger(uiState.dataSummary.failedConfigsCount.toLong(), language, numerals)
                            ),
                            onClick = onClearDeadConfigs,
                            testTag = "settings_clear_failed_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_clear_history),
                            subtitle = stringResource(
                                R.string.settings_clear_history_desc,
                                NumberFormatter.formatInteger(uiState.dataSummary.historyCount.toLong(), language, numerals)
                            ),
                            onClick = onClearTestHistory
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_clear_cache),
                            subtitle = stringResource(
                                R.string.settings_clear_cache_desc,
                                NumberFormatter.formatBytes(uiState.dataSummary.singBoxCacheBytes, language, numerals)
                            ),
                            onClick = onClearCache
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_clear_tombstones),
                            subtitle = stringResource(R.string.settings_clear_tombstones_desc),
                            onClick = onClearTombstones
                        )
                    }
                }

                // 8b. Diagnostics
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.BugReport,
                        title = stringResource(R.string.settings_sec_diagnostics)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.settings_diagnostics_view),
                            subtitle = stringResource(R.string.settings_diagnostics_view_desc),
                            onClick = {
                                onRefreshDiagnostics()
                                showDiagnosticsDialog = true
                            },
                            testTag = "settings_diagnostics_view_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_diagnostics_export),
                            subtitle = stringResource(R.string.settings_diagnostics_export_desc),
                            onClick = onShareDiagnostics,
                            testTag = "settings_diagnostics_export_row"
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsActionRow(
                            title = stringResource(R.string.settings_diagnostics_clear),
                            subtitle = stringResource(R.string.settings_diagnostics_clear_desc),
                            onClick = onClearDiagnostics,
                            testTag = "settings_diagnostics_clear_row"
                        )
                    }
                }

                // 9. About
                item {
                    SettingsSectionCard(
                        icon = Icons.Rounded.Info,
                        title = stringResource(R.string.settings_sec_about)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = stringResource(R.string.settings_about_core, uiState.coreName) + " • " + if (uiState.isCoreAvailable) {
                                    stringResource(R.string.settings_about_core_ready)
                                } else {
                                    stringResource(R.string.settings_about_core_missing)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.settings_about_disclaimer),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLanguageDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_language),
            options = AppLanguage.entries.map { it to stringResource(it.nativeNameRes) },
            selected = settings.language,
            onSelect = { onSetLanguage(it); showLanguageDialog = false },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showNumeralsDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_numerals),
            options = listOf(
                NumeralsMode.AUTO to stringResource(R.string.settings_numerals_auto),
                NumeralsMode.WESTERN to stringResource(R.string.settings_numerals_western),
                NumeralsMode.LOCAL to stringResource(R.string.settings_numerals_local)
            ),
            selected = settings.numeralsMode,
            onSelect = { onSetNumerals(it); showNumeralsDialog = false },
            onDismiss = { showNumeralsDialog = false }
        )
    }

    if (showCalendarDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_calendar),
            options = listOf(
                CalendarMode.AUTO to stringResource(R.string.settings_calendar_auto),
                CalendarMode.JALALI to stringResource(R.string.settings_calendar_jalali),
                CalendarMode.GREGORIAN to stringResource(R.string.settings_calendar_gregorian)
            ),
            selected = settings.calendarMode,
            onSelect = { onSetCalendar(it); showCalendarDialog = false },
            onDismiss = { showCalendarDialog = false }
        )
    }

    if (showThemeDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = listOf(
                ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                ThemeMode.DARK to stringResource(R.string.settings_theme_dark)
            ),
            selected = settings.themeMode,
            onSelect = { onSetTheme(it); showThemeDialog = false },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showDnsDialog) {
        DnsSettingsDialog(
            initialPrimary = settings.primaryDns,
            initialFallback = settings.fallbackDns,
            initialIpv6 = settings.enableIpv6,
            initialLeakPrevention = settings.dnsLeakPrevention,
            onDismiss = { showDnsDialog = false },
            onSave = { p, f, ipv6, leak -> onSaveDns(p, f, ipv6, leak); showDnsDialog = false }
        )
    }

    if (showSplitTunnelDialog) {
        SplitTunnelDialog(
            initialMode = settings.splitTunnelMode,
            initialPackages = settings.splitTunnelPackages,
            installedApps = installedApps,
            isLoadingApps = isLoadingApps,
            isVpnActive = uiState.isVpnActive,
            language = language,
            numerals = numerals,
            onDismiss = { showSplitTunnelDialog = false },
            onSave = { mode, pkgs -> onSaveSplitTunnel(mode, pkgs); showSplitTunnelDialog = false }
        )
    }

    if (showAutoConnectFiltersDialog) {
        AutoConnectFiltersDialog(
            initialProtocol = settings.preferredProtocol,
            initialPreferredCountries = settings.preferredCountries,
            initialExcludedCountries = settings.excludedCountries,
            onDismiss = { showAutoConnectFiltersDialog = false },
            onSave = { proto, pref, excl ->
                onSetAutoConnectFilters(proto, pref, excl)
                showAutoConnectFiltersDialog = false
            }
        )
    }

    if (showWeightsDialog) {
        ScoringWeightsDialog(
            initialLatency = settings.weightLatency,
            initialDownload = settings.weightDownload,
            initialPacketLoss = settings.weightPacketLoss,
            initialStability = settings.weightStability,
            initialUpload = settings.weightUpload,
            language = language,
            numerals = numerals,
            onDismiss = { showWeightsDialog = false },
            onSave = { l, d, p, s, u ->
                onSetScoringWeights(l, d, p, s, u)
                showWeightsDialog = false
            }
        )
    }

    if (showMirrorDialog) {
        var mirror by remember(settings.telegramMirrorBaseUrl) { mutableStateOf(settings.telegramMirrorBaseUrl) }
        AlertDialog(
            onDismissRequest = { showMirrorDialog = false },
            title = { Text(stringResource(R.string.settings_telegram_mirror)) },
            text = {
                OutlinedTextField(
                    value = mirror,
                    onValueChange = { mirror = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { onSaveTelegramMirror(mirror); showMirrorDialog = false }) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showMirrorDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showBaselineUrlsDialog) {
        var urlsText by remember(settings.baselineProbeUrls) { mutableStateOf(settings.baselineProbeUrls.joinToString("\n")) }
        AlertDialog(
            onDismissRequest = { showBaselineUrlsDialog = false },
            title = { Text(stringResource(R.string.settings_baseline_urls)) },
            text = {
                OutlinedTextField(
                    value = urlsText,
                    onValueChange = { urlsText = it },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { onSaveBaselineUrls(urlsText); showBaselineUrlsDialog = false }) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBaselineUrlsDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showDiagnosticsDialog) {
        DiagnosticsReportDialog(
            report = diagnosticReport,
            onShare = onShareDiagnostics,
            onClear = onClearDiagnostics,
            onDismiss = { showDiagnosticsDialog = false }
        )
    }
}

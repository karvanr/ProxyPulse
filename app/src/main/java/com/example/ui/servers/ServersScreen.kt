package com.example.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.data.collector.ManualImportPreview
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.testing.TestProgress
import com.example.ui.components.formatVpnError
import com.example.ui.qr.QrExportDialog
import kotlinx.coroutines.launch

@Composable
fun ServersRouteScreen(
    onOpenServerDetail: (Long) -> Unit,
    onRequestVpnPermission: () -> Unit,
    onNavigateToRepositories: () -> Unit = {},
    onNavigateToAddConfig: () -> Unit = {},
    onNavigateToTesting: () -> Unit = {},
    viewModel: ServersViewModel = hiltViewModel(),
    settings: UserSettings = UserSettings()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingQrPreview by viewModel.pendingQrPreview.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            val lang = settings.language
            val num = settings.numeralsMode
            when (event) {
                ServersUiEvent.RequestVpnPermission -> onRequestVpnPermission()
                is ServersUiEvent.ConnectRejected -> snackbarHostState.showSnackbar(
                    formatVpnError(context, event.reason)
                )
                is ServersUiEvent.DeadConfigsDeleted -> snackbarHostState.showSnackbar(
                    context.getString(
                        R.string.servers_dead_cleared,
                        NumberFormatter.formatInteger(event.count.toLong(), lang, num)
                    )
                )
                is ServersUiEvent.CountriesResolved -> snackbarHostState.showSnackbar(
                    context.getString(
                        R.string.countries_resolved_count,
                        NumberFormatter.formatInteger(event.count.toLong(), lang, num)
                    )
                )
                is ServersUiEvent.TestRunFailed -> snackbarHostState.showSnackbar(
                    context.getString(R.string.testing_run_failed_msg, event.message)
                )
                else -> Unit
            }
        }
    }

    ServersScreen(
        uiState = uiState,
        pendingQrPreview = pendingQrPreview,
        language = settings.language,
        numeralsMode = settings.numeralsMode,
        snackbarHostState = snackbarHostState,
        onSearchQueryChange = viewModel::setSearchQuery,
        onSortByChange = viewModel::setSortBy,
        onHealthFilterChange = viewModel::setHealthFilter,
        onProtocolFilterChange = viewModel::setProtocolFilter,
        onCountryFilterChange = viewModel::setCountryFilter,
        onMaxPingChange = viewModel::setMaxPingMs,
        onClearAllFilters = viewModel::clearAllFilters,
        onActivateServer = viewModel::activateServer,
        onActivateAutoBest = viewModel::activateAutoBest,
        onTestSingleDelay = viewModel::testSingleDelay,
        onTestSingleSpeed = viewModel::testSingleSpeed,
        onStartTestDelayOnly = viewModel::startTestDelayOnly,
        onStartSpeedTestBatch = viewModel::startSpeedTestBatch,
        onPauseTests = viewModel::pauseTests,
        onResumeTests = viewModel::resumeTests,
        onStopTests = viewModel::stopTests,
        onSelectPreferred = viewModel::selectAsPreferred,
        onToggleFavorite = viewModel::toggleFavorite,
        onSetEnabled = viewModel::setEnabled,
        onUpdateRemark = viewModel::updateRemark,
        onDeleteConfig = viewModel::deleteConfig,
        onDeleteDeadConfigs = viewModel::deleteDeadConfigs,
        onResolveMissingCountries = viewModel::resolveMissingCountries,
        onOpenServerDetail = onOpenServerDetail,
        onCopyUri = { cfg ->
            clipboard.setText(AnnotatedString(cfg.rawUri))
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.server_detail_copied)) }
        },
        onConfirmQrPreview = viewModel::confirmQrPreviewImport,
        onDismissQrPreview = viewModel::dismissQrPreview,
        onNavigateToRepositories = onNavigateToRepositories,
        onNavigateToAddConfig = onNavigateToAddConfig,
        onNavigateToTesting = onNavigateToTesting
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    uiState: ServersUiState,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String) -> Unit,
    onSortByChange: (ServerSortBy) -> Unit,
    onHealthFilterChange: (ServerHealthFilter) -> Unit,
    onProtocolFilterChange: (ProxyProtocol?) -> Unit,
    onCountryFilterChange: (String?) -> Unit,
    onMaxPingChange: (Int?) -> Unit,
    onClearAllFilters: () -> Unit,
    onActivateServer: (ProxyConfig) -> Unit,
    onActivateAutoBest: () -> Unit,
    onTestSingleDelay: (ProxyConfig) -> Unit,
    onTestSingleSpeed: (ProxyConfig) -> Unit,
    onStartTestDelayOnly: () -> Unit,
    onStartSpeedTestBatch: () -> Unit,
    onPauseTests: () -> Unit,
    onResumeTests: () -> Unit,
    onStopTests: () -> Unit,
    onSelectPreferred: (ProxyConfig) -> Unit,
    onToggleFavorite: (ProxyConfig) -> Unit,
    onSetEnabled: (ProxyConfig, Boolean) -> Unit,
    onUpdateRemark: (Long, String) -> Unit,
    onDeleteConfig: (Long) -> Unit,
    onDeleteDeadConfigs: () -> Unit,
    onResolveMissingCountries: () -> Unit,
    onOpenServerDetail: (Long) -> Unit,
    onCopyUri: (ProxyConfig) -> Unit,
    onNavigateToRepositories: () -> Unit,
    onNavigateToAddConfig: () -> Unit,
    onNavigateToTesting: () -> Unit,
    pendingQrPreview: ManualImportPreview? = null,
    onConfirmQrPreview: () -> Unit = {},
    onDismissQrPreview: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val appLocale = remember(language) { language.toLocale() }
    val scope = rememberCoroutineScope()

    var renameTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var deleteTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var exportQrTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }
    var showCountriesGrouping by rememberSaveable { mutableStateOf(false) }

    val isTestingActive = uiState.testProgress is TestProgress.CheckingBaseline ||
        uiState.testProgress is TestProgress.Running
    val hasDeletableFailed = uiState.allConfigs.any { it.consecutiveFailures > 0 && !it.isFavorite }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
        containerColor = Color.Transparent,
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("servers_bottom_action_bar")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 820.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = onStartTestDelayOnly,
                                enabled = !isTestingActive && uiState.allConfigs.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("servers_bottom_test_delay")
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.servers_bottom_test_delay),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalButton(
                                onClick = onStartSpeedTestBatch,
                                enabled = !isTestingActive && uiState.allConfigs.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("servers_bottom_speed_test")
                            ) {
                                Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.servers_bottom_speed_test),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = onNavigateToAddConfig,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("servers_bottom_add_proxy")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.servers_bottom_add_proxy),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(10.dp))

                // Clean Hiddify-style Header + Repositories / Testing / Overflow Menu
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.servers_title),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )
                        val statsText = stringResource(
                            R.string.servers_header_stats,
                            NumberFormatter.formatInteger(uiState.totalCount.toLong(), language, numeralsMode),
                            NumberFormatter.formatInteger(uiState.workingCount.toLong(), language, numeralsMode),
                            NumberFormatter.formatInteger(uiState.failedCount.toLong(), language, numeralsMode),
                            NumberFormatter.formatInteger(uiState.untestedCount.toLong(), language, numeralsMode)
                        )
                        Text(
                            text = statsText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onNavigateToRepositories,
                            modifier = Modifier.testTag("servers_open_repositories_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RssFeed,
                                contentDescription = stringResource(R.string.servers_subtab_repositories)
                            )
                        }
                        IconButton(
                            onClick = onNavigateToTesting,
                            modifier = Modifier.testTag("servers_open_testing_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = stringResource(R.string.servers_subtab_testing)
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showHeaderMenu = true },
                                modifier = Modifier.testTag("servers_header_more_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.servers_more_cd)
                                )
                            }
                            DropdownMenu(
                                expanded = showHeaderMenu,
                                onDismissRequest = { showHeaderMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (showCountriesGrouping) {
                                                    R.string.servers_flat_list
                                                } else {
                                                    R.string.servers_group_by_country
                                                }
                                            )
                                        )
                                    },
                                    onClick = {
                                        showHeaderMenu = false
                                        showCountriesGrouping = !showCountriesGrouping
                                    },
                                    modifier = Modifier.testTag("servers_toggle_country_grouping")
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.servers_subtab_add_config)) },
                                    onClick = {
                                        showHeaderMenu = false
                                        onNavigateToAddConfig()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.countries_resolve_action)) },
                                    enabled = !uiState.isResolvingCountries,
                                    onClick = {
                                        showHeaderMenu = false
                                        onResolveMissingCountries()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.servers_clear_failed)) },
                                    enabled = hasDeletableFailed,
                                    onClick = {
                                        showHeaderMenu = false
                                        onDeleteDeadConfigs()
                                    },
                                    modifier = Modifier.testTag("servers_clear_failed_button")
                                )
                            }
                        }
                    }
                }

                // Inline Live Testing Strip when running or failed
                if (isTestingActive || uiState.testProgress is TestProgress.Failed) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val elapsedMs = uiState.testStartedAtMs?.let {
                        (System.currentTimeMillis() - it).coerceAtLeast(0L)
                    } ?: 0L
                    LiveTestingProgressStrip(
                        progress = uiState.testProgress,
                        isPaused = uiState.isTestPaused,
                        elapsedMs = elapsedMs,
                        compact = true,
                        language = language,
                        numeralsMode = numeralsMode
                    )
                    if (isTestingActive) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !uiState.isTestPaused,
                                onClick = { if (uiState.isTestPaused) onResumeTests() else onPauseTests() },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (uiState.isTestPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        stringResource(
                                            if (uiState.isTestPaused) R.string.testing_resume else R.string.testing_pause
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("servers_quick_pause_resume")
                            )
                            FilterChip(
                                selected = false,
                                onClick = onStopTests,
                                leadingIcon = { Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(stringResource(R.string.testing_stop)) },
                                modifier = Modifier.testTag("servers_quick_stop")
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (showCountriesGrouping) {
                        ServersCountriesTab(
                            countryGroups = uiState.countryGroups,
                            isResolvingCountries = uiState.isResolvingCountries,
                            appLocale = appLocale,
                            language = language,
                            numeralsMode = numeralsMode,
                            onResolveMissingCountries = onResolveMissingCountries,
                            onFilterByCountryInAll = { code ->
                                onCountryFilterChange(code)
                                showCountriesGrouping = false
                            },
                            onActivateServer = onActivateServer,
                            onOpenServerDetail = onOpenServerDetail
                        )
                    } else {
                        ServersAllTab(
                            uiState = uiState,
                            appLocale = appLocale,
                            language = language,
                            numeralsMode = numeralsMode,
                            onSearchQueryChange = onSearchQueryChange,
                            onHealthFilterChange = onHealthFilterChange,
                            onProtocolFilterChange = onProtocolFilterChange,
                            onCountryFilterChange = onCountryFilterChange,
                            onMaxPingChange = onMaxPingChange,
                            onClearAllFilters = onClearAllFilters,
                            onOpenFilterSheet = { showFilterSheet = true },
                            onOpenServerDetail = onOpenServerDetail,
                            onActivateServer = onActivateServer,
                            onActivateAutoBest = onActivateAutoBest,
                            onTestSingleDelay = onTestSingleDelay,
                            onTestSingleSpeed = onTestSingleSpeed,
                            onSelectPreferred = onSelectPreferred,
                            onToggleFavorite = onToggleFavorite,
                            onToggleEnabled = { onSetEnabled(it, !it.isEnabled) },
                            onRequestRename = { renameTarget = it },
                            onRequestExportQr = { exportQrTarget = it },
                            onCopyUri = onCopyUri,
                            onRequestDelete = { deleteTarget = it },
                            onOpenRepositories = onNavigateToRepositories
                        )
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        ServersFilterSheet(
            uiState = uiState,
            appLocale = appLocale,
            language = language,
            numeralsMode = numeralsMode,
            onSortByChange = onSortByChange,
            onHealthFilterChange = onHealthFilterChange,
            onProtocolFilterChange = onProtocolFilterChange,
            onCountryFilterChange = onCountryFilterChange,
            onMaxPingChange = onMaxPingChange,
            onResolveMissingCountries = onResolveMissingCountries,
            onClearAllFilters = onClearAllFilters,
            onDismiss = { showFilterSheet = false }
        )
    }

    renameTarget?.let { target ->
        RenameServerDialog(
            initialRemark = target.remark,
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                onUpdateRemark(target.id, newName)
                renameTarget = null
            }
        )
    }

    deleteTarget?.let { target ->
        DeleteServerConfirmDialog(
            target = target,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                onDeleteConfig(target.id)
                deleteTarget = null
            }
        )
    }

    exportQrTarget?.let { target ->
        QrExportDialog(
            config = target,
            onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
            onDismiss = { exportQrTarget = null }
        )
    }

    if (pendingQrPreview != null) {
        QrPreviewDialog(
            preview = pendingQrPreview,
            language = language,
            numeralsMode = numeralsMode,
            onConfirm = onConfirmQrPreview,
            onDismiss = onDismissQrPreview
        )
    }
}

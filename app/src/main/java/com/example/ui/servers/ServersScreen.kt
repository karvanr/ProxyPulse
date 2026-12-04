package com.example.ui.servers

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepoId
import com.example.domain.collector.CollectionProgress
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SourceType
import com.example.domain.model.TelegramProxy
import com.example.domain.testing.TestProgress
import com.example.ui.components.formatCollectionError
import com.example.ui.components.formatVpnError
import com.example.ui.qr.QrExportDialog
import com.example.ui.qr.QrScannerDialog
import kotlinx.coroutines.launch

@Composable
fun ServersRouteScreen(
    onOpenServerDetail: (Long) -> Unit,
    onRequestVpnPermission: () -> Unit,
    viewModel: ServersViewModel = hiltViewModel(),
    settings: UserSettings = UserSettings(),
    requestedTabIndex: Int = 0,
    tabRequestNonce: Int = 0
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingQrPreview by viewModel.pendingQrPreview.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var selectedTabIndex by rememberSaveable {
        mutableIntStateOf(requestedTabIndex.coerceIn(0, ServersSectionTab.entries.lastIndex))
    }
    var lastHandledNonce by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(tabRequestNonce) {
        if (tabRequestNonce > lastHandledNonce) {
            lastHandledNonce = tabRequestNonce
            selectedTabIndex = requestedTabIndex.coerceIn(0, ServersSectionTab.entries.lastIndex)
        }
    }
    val selectedTab = ServersSectionTab.entries.getOrElse(selectedTabIndex) { ServersSectionTab.SERVERS }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importFromFileUri(uri)
    }

    val qrImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.decodeQrFromImageUri(uri)
    }

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            val lang = settings.language
            val num = settings.numeralsMode
            when (event) {
                ServersUiEvent.RequestVpnPermission -> onRequestVpnPermission()
                is ServersUiEvent.ConnectRejected -> snackbarHostState.showSnackbar(formatVpnError(context, event.reason))
                is ServersUiEvent.DeadConfigsDeleted -> snackbarHostState.showSnackbar(
                    context.getString(R.string.servers_dead_cleared, NumberFormatter.formatInteger(event.count.toLong(), lang, num))
                )
                is ServersUiEvent.CountriesResolved -> snackbarHostState.showSnackbar(
                    context.getString(R.string.countries_resolved_count, NumberFormatter.formatInteger(event.count.toLong(), lang, num))
                )
                is ServersUiEvent.SourceAdded -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_added, event.source.name)
                )
                is ServersUiEvent.DuplicateSource -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_duplicate, event.existingName)
                )
                ServersUiEvent.InvalidSourceInput -> snackbarHostState.showSnackbar(context.getString(R.string.sources_fb_invalid_input))
                ServersUiEvent.CleartextHttpBlocked -> snackbarHostState.showSnackbar(context.getString(R.string.sources_fb_cleartext_blocked))
                ServersUiEvent.QrImageDecodeFailed -> snackbarHostState.showSnackbar(context.getString(R.string.qr_decode_no_code_found))
                ServersUiEvent.DefaultSourcesRestored -> snackbarHostState.showSnackbar(context.getString(R.string.sources_defaults_restored))
                is ServersUiEvent.GithubMirrorSaved -> {
                    val res = if (event.valid) R.string.settings_fb_saved else R.string.sources_fb_invalid_input
                    snackbarHostState.showSnackbar(context.getString(res))
                }
                is ServersUiEvent.SingleCollectionFinished -> {
                    val r = event.report
                    val msg = if (r.error != null) {
                        "${r.sourceName}: ${formatCollectionError(context, r.error)}"
                    } else {
                        context.getString(
                            R.string.sources_fb_single_done,
                            r.sourceName,
                            NumberFormatter.formatInteger(r.newlyAddedCount.toLong(), lang, num),
                            NumberFormatter.formatInteger(r.duplicateCount.toLong(), lang, num)
                        )
                    }
                    snackbarHostState.showSnackbar(msg)
                }
                is ServersUiEvent.ManualImportFinished -> {
                    val out = event.outcome
                    val detectedUrl = out.detectedSubscriptionUrl
                    if (detectedUrl != null) {
                        val res = snackbarHostState.showSnackbar(
                            message = context.getString(R.string.sources_fb_sub_detected),
                            actionLabel = context.getString(R.string.common_add),
                            duration = SnackbarDuration.Long
                        )
                        if (res == SnackbarResult.ActionPerformed) {
                            viewModel.addUrlSource(detectedUrl, SourceType.SUBSCRIPTION_URL, null)
                        }
                    } else if (out.error != null) {
                        snackbarHostState.showSnackbar(formatCollectionError(context, out.error))
                    } else {
                        snackbarHostState.showSnackbar(
                            context.getString(
                                R.string.sources_fb_manual_done,
                                NumberFormatter.formatInteger(out.newlyAddedCount.toLong(), lang, num),
                                NumberFormatter.formatInteger(out.duplicateCount.toLong(), lang, num),
                                NumberFormatter.formatInteger(out.failedCount.toLong(), lang, num)
                            )
                        )
                    }
                }
                is ServersUiEvent.TelegramProxyChecked -> {
                    val res = if (event.reachable) R.string.telegram_proxy_reachable else R.string.testing_status_failed
                    snackbarHostState.showSnackbar(context.getString(res))
                }
            }
        }
    }

    LaunchedEffect(uiState.collectionProgress) {
        val cp = uiState.collectionProgress
        if (cp is CollectionProgress.Completed) {
            val b = cp.report
            snackbarHostState.showSnackbar(
                context.getString(
                    R.string.sources_fb_batch_done,
                    NumberFormatter.formatInteger(b.totalNewlyAdded.toLong(), settings.language, settings.numeralsMode),
                    NumberFormatter.formatInteger(b.succeededSources.toLong(), settings.language, settings.numeralsMode),
                    NumberFormatter.formatInteger(b.reports.size.toLong(), settings.language, settings.numeralsMode)
                )
            )
        }
    }

    ServersScreen(
        uiState = uiState,
        selectedTab = selectedTab,
        onSelectTab = { selectedTabIndex = it.ordinal },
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
        onTestSingle = viewModel::testSingleConfig,
        onStartTestAll = viewModel::startTestAll,
        onStartTestSelected = viewModel::startTestSelected,
        onStartTestVisible = viewModel::startTestVisible,
        onStartTestUntested = viewModel::startTestUntested,
        onPauseTests = viewModel::pauseTests,
        onResumeTests = viewModel::resumeTests,
        onStopTests = viewModel::stopTests,
        onToggleSpeedTest = viewModel::setRunStage3SpeedTest,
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
        onAddTelegramSource = viewModel::addTelegramSource,
        onAddUrlSource = viewModel::addUrlSource,
        onUpdateTelegramSettings = viewModel::updateTelegramSettings,
        onUpdateUrlSourceDetails = viewModel::updateUrlSourceDetails,
        onSetSourceEnabled = viewModel::setSourceEnabled,
        onDeleteSource = viewModel::deleteSource,
        onCollectSingleSource = viewModel::collectSingleSource,
        onCollectAllEnabled = viewModel::collectAllEnabled,
        onCancelBatchCollection = viewModel::cancelBatchCollection,
        onRestoreDefaultSources = viewModel::restoreDefaultSources,
        onImportText = { viewModel.importClipboardOrText(it) },
        onPreviewQrPayload = { viewModel.previewQrPayload(it) },
        onConfirmQrPreview = viewModel::confirmQrPreviewImport,
        onDismissQrPreview = viewModel::dismissQrPreview,
        onPickFile = { fileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
        onPickQrImage = { qrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onCheckTelegramProxy = viewModel::checkTelegramProxy,
        onCopyTelegramProxy = { proxy ->
            clipboard.setText(AnnotatedString(proxy.telegramDeepLink))
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.server_detail_copied)) }
        },
        onOpenTelegramProxy = { proxy ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(proxy.telegramDeepLink))
            runCatching { context.startActivity(intent) }.onFailure {
                scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.telegram_app_not_installed)) }
            }
        },
        onDeleteTelegramProxy = viewModel::deleteTelegramProxy,
        onSetUseAllRepositories = viewModel::setUseAllRepositories,
        onSetRepoSelected = viewModel::setBuiltInRepositorySelected,
        onSaveGithubMirror = viewModel::setGithubMirrorBaseUrl,
        onCollectRepository = viewModel::collectRepository
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    uiState: ServersUiState,
    selectedTab: ServersSectionTab,
    onSelectTab: (ServersSectionTab) -> Unit,
    pendingQrPreview: com.example.data.collector.ManualImportPreview?,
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
    onTestSingle: (ProxyConfig) -> Unit,
    onStartTestAll: () -> Unit,
    onStartTestVisible: () -> Unit,
    onStartTestUntested: () -> Unit,
    onPauseTests: () -> Unit,
    onResumeTests: () -> Unit,
    onStopTests: () -> Unit,
    onToggleSpeedTest: (Boolean) -> Unit,
    onSelectPreferred: (ProxyConfig) -> Unit,
    onToggleFavorite: (ProxyConfig) -> Unit,
    onSetEnabled: (ProxyConfig, Boolean) -> Unit,
    onUpdateRemark: (Long, String) -> Unit,
    onDeleteConfig: (Long) -> Unit,
    onDeleteDeadConfigs: () -> Unit,
    onResolveMissingCountries: () -> Unit,
    onOpenServerDetail: (Long) -> Unit,
    onCopyUri: (ProxyConfig) -> Unit,
    onAddTelegramSource: (String, String?, Int, Int) -> Unit,
    onAddUrlSource: (String, SourceType, String?) -> Unit,
    onUpdateTelegramSettings: (Long, String, Int, Int) -> Unit,
    onUpdateUrlSourceDetails: (Long, String, String) -> Unit,
    onSetSourceEnabled: (Long, Boolean) -> Unit,
    onDeleteSource: (Long) -> Unit,
    onCollectSingleSource: (Long) -> Unit,
    onCollectAllEnabled: () -> Unit,
    onCancelBatchCollection: () -> Unit,
    onRestoreDefaultSources: () -> Unit,
    onImportText: (String) -> Unit,
    onPreviewQrPayload: (String) -> Unit,
    onConfirmQrPreview: () -> Unit,
    onDismissQrPreview: () -> Unit,
    onPickFile: () -> Unit,
    onPickQrImage: () -> Unit,
    onCheckTelegramProxy: (Long) -> Unit,
    onCopyTelegramProxy: (TelegramProxy) -> Unit,
    onOpenTelegramProxy: (TelegramProxy) -> Unit,
    onDeleteTelegramProxy: (Long) -> Unit,
    onStartTestSelected: () -> Unit = {},
    onSetUseAllRepositories: (Boolean) -> Unit = {},
    onSetRepoSelected: (String, Boolean) -> Unit = { _, _ -> },
    onSaveGithubMirror: (String) -> Unit = {},
    onCollectRepository: (BuiltInRepoId) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val appLocale = remember(language) { language.toLocale() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var renameTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var deleteTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var exportQrTarget by remember { mutableStateOf<ProxyConfig?>(null) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var addSourceInitialType by remember { mutableStateOf(SourceType.TELEGRAM_CHANNEL) }
    var showManualImportDialog by remember { mutableStateOf(false) }
    var manualImportSingleMode by remember { mutableStateOf(false) }
    var showQrScannerDialog by remember { mutableStateOf(false) }
    var editingSource by remember { mutableStateOf<ConfigSource?>(null) }
    var deleteSourceTarget by remember { mutableStateOf<ConfigSource?>(null) }
    var showCountriesInServersTab by rememberSaveable { mutableStateOf(false) }

    val isTestingActive = uiState.testProgress is TestProgress.CheckingBaseline || uiState.testProgress is TestProgress.Running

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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(10.dp))

                // Title & Stats Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.nav_servers),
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onDeleteDeadConfigs,
                        enabled = uiState.allConfigs.any { it.consecutiveFailures > 0 && !it.isFavorite },
                        modifier = Modifier.testTag("servers_clear_failed_button")
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.servers_clear_failed))
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 4 Internal Sub-Tabs: Servers | Repositories | Add Config | Testing
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val useScrollableTabs = maxWidth < 360.dp
                    val subTabs: @Composable () -> Unit = {
                        @Composable
                        fun CompactSubTab(
                            selected: Boolean,
                            onClick: () -> Unit,
                            label: String,
                            tag: String
                        ) {
                            Tab(
                                selected = selected,
                                onClick = onClick,
                                modifier = Modifier.testTag(tag)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                                )
                            }
                        }
                        CompactSubTab(
                            selected = selectedTab == ServersSectionTab.SERVERS,
                            onClick = { onSelectTab(ServersSectionTab.SERVERS) },
                            label = stringResource(R.string.servers_subtab_servers),
                            tag = "servers_subtab_servers"
                        )
                        CompactSubTab(
                            selected = selectedTab == ServersSectionTab.REPOSITORIES,
                            onClick = { onSelectTab(ServersSectionTab.REPOSITORIES) },
                            label = stringResource(R.string.servers_subtab_repositories),
                            tag = "servers_subtab_repositories"
                        )
                        CompactSubTab(
                            selected = selectedTab == ServersSectionTab.ADD_CONFIG,
                            onClick = { onSelectTab(ServersSectionTab.ADD_CONFIG) },
                            label = stringResource(R.string.servers_subtab_add_config),
                            tag = "servers_subtab_add_config"
                        )
                        CompactSubTab(
                            selected = selectedTab == ServersSectionTab.TESTING,
                            onClick = { onSelectTab(ServersSectionTab.TESTING) },
                            label = stringResource(R.string.servers_subtab_testing),
                            tag = "servers_subtab_testing"
                        )
                    }
                    if (useScrollableTabs) {
                        SecondaryScrollableTabRow(
                            selectedTabIndex = selectedTab.ordinal,
                            edgePadding = 0.dp,
                            tabs = subTabs
                        )
                    } else {
                        SecondaryTabRow(
                            selectedTabIndex = selectedTab.ordinal,
                            tabs = subTabs
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (selectedTab) {
                        ServersSectionTab.SERVERS -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    FilterChip(
                                        selected = !showCountriesInServersTab,
                                        onClick = { showCountriesInServersTab = false },
                                        leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        label = { Text(stringResource(R.string.servers_tab_all)) },
                                        modifier = Modifier.testTag("servers_view_all_chip")
                                    )
                                    FilterChip(
                                        selected = showCountriesInServersTab,
                                        onClick = { showCountriesInServersTab = true },
                                        leadingIcon = { Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        label = { Text(stringResource(R.string.servers_tab_countries)) },
                                        modifier = Modifier.testTag("servers_view_countries_chip")
                                    )
                                    if (isTestingActive) {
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

                                if (isTestingActive) {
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
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    if (showCountriesInServersTab) {
                                        ServersCountriesTab(
                                            countryGroups = uiState.countryGroups,
                                            isResolvingCountries = uiState.isResolvingCountries,
                                            appLocale = appLocale,
                                            language = language,
                                            numeralsMode = numeralsMode,
                                            onResolveMissingCountries = onResolveMissingCountries,
                                            onFilterByCountryInAll = { code ->
                                                onCountryFilterChange(code)
                                                showCountriesInServersTab = false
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
                                            onSortByChange = onSortByChange,
                                            onHealthFilterChange = onHealthFilterChange,
                                            onProtocolFilterChange = onProtocolFilterChange,
                                            onCountryFilterChange = onCountryFilterChange,
                                            onMaxPingChange = onMaxPingChange,
                                            onClearAllFilters = onClearAllFilters,
                                            onOpenServerDetail = onOpenServerDetail,
                                            onActivateServer = onActivateServer,
                                            onTestSingle = onTestSingle,
                                            onSelectPreferred = onSelectPreferred,
                                            onToggleFavorite = onToggleFavorite,
                                            onToggleEnabled = { onSetEnabled(it, !it.isEnabled) },
                                            onRequestRename = { renameTarget = it },
                                            onRequestExportQr = { exportQrTarget = it },
                                            onCopyUri = onCopyUri,
                                            onRequestDelete = { deleteTarget = it },
                                            onOpenSourcesTab = { onSelectTab(ServersSectionTab.REPOSITORIES) }
                                        )
                                    }
                                }
                            }
                        }
                        ServersSectionTab.REPOSITORIES -> ServersRepositoriesTab(
                            sources = uiState.sources,
                            configCountsBySourceId = uiState.configCountsBySourceId,
                            settings = uiState.settings,
                            collectionProgress = uiState.collectionProgress,
                            language = language,
                            numeralsMode = numeralsMode,
                            onSetUseAllRepositories = onSetUseAllRepositories,
                            onSetRepoSelected = onSetRepoSelected,
                            onSaveGithubMirror = onSaveGithubMirror,
                            onCollectRepository = onCollectRepository,
                            onRefreshAll = onCollectAllEnabled,
                            onCancelRefresh = onCancelBatchCollection,
                            onOpenAddSource = {
                                addSourceInitialType = SourceType.TELEGRAM_CHANNEL
                                showAddSourceDialog = true
                            },
                            onRestoreDefaults = onRestoreDefaultSources,
                            onSetSourceEnabled = onSetSourceEnabled,
                            onCollectSingle = onCollectSingleSource,
                            onRequestEditSource = { editingSource = it },
                            onRequestDeleteSource = { deleteSourceTarget = it }
                        )
                        ServersSectionTab.ADD_CONFIG -> ServersAddConfigTab(
                            telegramProxies = uiState.telegramProxies,
                            lastManualImportOutcome = uiState.lastManualImportOutcome,
                            language = language,
                            numeralsMode = numeralsMode,
                            onOpenAddRepository = {
                                addSourceInitialType = SourceType.RAW_URL
                                showAddSourceDialog = true
                            },
                            onOpenAddSubscription = {
                                addSourceInitialType = SourceType.SUBSCRIPTION_URL
                                showAddSourceDialog = true
                            },
                            onOpenSingleConfig = {
                                manualImportSingleMode = true
                                showManualImportDialog = true
                            },
                            onOpenManualImport = {
                                manualImportSingleMode = false
                                showManualImportDialog = true
                            },
                            onImportText = onImportText,
                            onEmptyClipboard = {
                                scope.launch {
                                    snackbarHostState.showSnackbar(context.getString(R.string.add_config_clipboard_empty))
                                }
                            },
                            onLaunchQrScanner = { showQrScannerDialog = true },
                            onPickQrImage = onPickQrImage,
                            onPickFile = onPickFile,
                            onCheckTelegramProxy = onCheckTelegramProxy,
                            onCopyTelegramProxy = onCopyTelegramProxy,
                            onOpenTelegramProxy = onOpenTelegramProxy,
                            onDeleteTelegramProxy = onDeleteTelegramProxy
                        )
                        ServersSectionTab.TESTING -> ServersTestingTab(
                            uiState = uiState,
                            language = language,
                            numeralsMode = numeralsMode,
                            onStartTestAll = onStartTestAll,
                            onStartTestSelected = onStartTestSelected,
                            onStartTestUntested = onStartTestUntested,
                            onStartTestVisible = onStartTestVisible,
                            onTestSingle = onTestSingle,
                            onPauseTests = onPauseTests,
                            onResumeTests = onResumeTests,
                            onStopTests = onStopTests,
                            onToggleSpeedTest = onToggleSpeedTest,
                            onDeleteDeadConfigs = onDeleteDeadConfigs
                        )
                    }
                }
            }
        }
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

    if (showAddSourceDialog) {
        AddSourceDialog(
            initialType = addSourceInitialType,
            onDismiss = { showAddSourceDialog = false },
            onAddTelegram = { ch, name, pages, limit ->
                onAddTelegramSource(ch, name, pages, limit)
                showAddSourceDialog = false
            },
            onAddUrl = { url, type, name ->
                onAddUrlSource(url, type, name)
                showAddSourceDialog = false
            }
        )
    }

    editingSource?.let { src ->
        if (src.type == SourceType.TELEGRAM_CHANNEL) {
            EditTelegramSourceDialog(
                source = src,
                onDismiss = { editingSource = null },
                onSave = { name, pages, limit ->
                    onUpdateTelegramSettings(src.id, name, pages, limit)
                    editingSource = null
                }
            )
        } else {
            EditUrlSourceDialog(
                source = src,
                onDismiss = { editingSource = null },
                onSave = { name, url ->
                    onUpdateUrlSourceDetails(src.id, name, url)
                    editingSource = null
                }
            )
        }
    }

    deleteSourceTarget?.let { src ->
        AlertDialog(
            onDismissRequest = { deleteSourceTarget = null },
            title = { Text(stringResource(R.string.sources_delete_confirm_title)) },
            text = {
                Text(
                    if (src.isBuiltIn) {
                        stringResource(R.string.sources_delete_builtin_confirm_body, src.name)
                    } else {
                        stringResource(R.string.sources_delete_confirm_body, src.name)
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSource(src.id)
                        deleteSourceTarget = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteSourceTarget = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showManualImportDialog) {
        ManualImportDialog(
            singleConfigMode = manualImportSingleMode,
            onDismiss = { showManualImportDialog = false },
            onImportText = {
                onImportText(it)
                showManualImportDialog = false
            },
            onPreviewQrPayload = {
                onPreviewQrPayload(it)
                showManualImportDialog = false
            },
            onPickFile = {
                showManualImportDialog = false
                onPickFile()
            },
            onLaunchQrCamera = {
                showManualImportDialog = false
                showQrScannerDialog = true
            },
            onPickQrImage = {
                showManualImportDialog = false
                onPickQrImage()
            }
        )
    }

    if (showQrScannerDialog) {
        QrScannerDialog(
            onDismiss = { showQrScannerDialog = false },
            onQrDetected = { payload ->
                showQrScannerDialog = false
                onPreviewQrPayload(payload)
            },
            onPickImageInstead = {
                showQrScannerDialog = false
                onPickQrImage()
            }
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

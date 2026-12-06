package com.example.ui.servers

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.i18n.NumberFormatter
import com.example.data.preferences.UserSettings
import com.example.domain.collector.CollectionProgress
import com.example.domain.model.ConfigSource
import com.example.domain.model.SourceType
import com.example.ui.components.formatCollectionError
import com.example.ui.components.formatVpnError
import com.example.ui.qr.QrScannerDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepositoriesRouteScreen(
    onNavigateBack: () -> Unit,
    viewModel: ServersViewModel = hiltViewModel(),
    settings: UserSettings = UserSettings()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var showAddSourceDialog by remember { mutableStateOf(false) }
    var editingSource by remember { mutableStateOf<ConfigSource?>(null) }
    var deleteSourceTarget by remember { mutableStateOf<ConfigSource?>(null) }

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            val lang = settings.language
            val num = settings.numeralsMode
            when (event) {
                is ServersUiEvent.SourceAdded -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_added, event.source.name)
                )
                is ServersUiEvent.DuplicateSource -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_duplicate, event.existingName)
                )
                ServersUiEvent.InvalidSourceInput -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_invalid_input)
                )
                ServersUiEvent.CleartextHttpBlocked -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_cleartext_blocked)
                )
                ServersUiEvent.DefaultSourcesRestored -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_defaults_restored)
                )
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
                else -> Unit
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.servers_subtab_repositories)) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("repositories_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            ServersRepositoriesTab(
                sources = uiState.sources,
                configCountsBySourceId = uiState.configCountsBySourceId,
                settings = uiState.settings,
                collectionProgress = uiState.collectionProgress,
                language = settings.language,
                numeralsMode = settings.numeralsMode,
                onSetUseAllRepositories = viewModel::setUseAllRepositories,
                onSetRepoSelected = viewModel::setBuiltInRepositorySelected,
                onSaveGithubMirror = viewModel::setGithubMirrorBaseUrl,
                onCollectRepository = viewModel::collectRepository,
                onRefreshAll = viewModel::collectAllEnabled,
                onCancelRefresh = viewModel::cancelBatchCollection,
                onOpenAddSource = { showAddSourceDialog = true },
                onRestoreDefaults = viewModel::restoreDefaultSources,
                onSetSourceEnabled = viewModel::setSourceEnabled,
                onCollectSingle = viewModel::collectSingleSource,
                onRequestEditSource = { editingSource = it },
                onRequestDeleteSource = { deleteSourceTarget = it },
                modifier = Modifier.widthIn(max = 820.dp)
            )
        }
    }

    if (showAddSourceDialog) {
        AddSourceDialog(
            initialType = SourceType.TELEGRAM_CHANNEL,
            onDismiss = { showAddSourceDialog = false },
            onAddTelegram = { ch, name, pages, limit ->
                viewModel.addTelegramSource(ch, name, pages, limit)
                showAddSourceDialog = false
            },
            onAddUrl = { url, type, name ->
                viewModel.addUrlSource(url, type, name)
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
                    viewModel.updateTelegramSettings(src.id, name, pages, limit)
                    editingSource = null
                }
            )
        } else {
            EditUrlSourceDialog(
                source = src,
                onDismiss = { editingSource = null },
                onSave = { name, url ->
                    viewModel.updateUrlSourceDetails(src.id, name, url)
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
                        viewModel.deleteSource(src.id)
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddConfigRouteScreen(
    onNavigateBack: () -> Unit,
    viewModel: ServersViewModel = hiltViewModel(),
    settings: UserSettings = UserSettings()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingQrPreview by viewModel.pendingQrPreview.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var showAddSourceDialog by remember { mutableStateOf(false) }
    var addSourceInitialType by remember { mutableStateOf(SourceType.RAW_URL) }
    var showManualImportDialog by remember { mutableStateOf(false) }
    var manualImportSingleMode by remember { mutableStateOf(false) }
    var showQrScannerDialog by remember { mutableStateOf(false) }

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
                is ServersUiEvent.SourceAdded -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_added, event.source.name)
                )
                is ServersUiEvent.DuplicateSource -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_duplicate, event.existingName)
                )
                ServersUiEvent.InvalidSourceInput -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_invalid_input)
                )
                ServersUiEvent.CleartextHttpBlocked -> snackbarHostState.showSnackbar(
                    context.getString(R.string.sources_fb_cleartext_blocked)
                )
                ServersUiEvent.QrImageDecodeFailed -> snackbarHostState.showSnackbar(
                    context.getString(R.string.qr_decode_no_code_found)
                )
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
                else -> Unit
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.servers_subtab_add_config)) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("add_config_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            ServersAddConfigTab(
                telegramProxies = uiState.telegramProxies,
                lastManualImportOutcome = uiState.lastManualImportOutcome,
                language = settings.language,
                numeralsMode = settings.numeralsMode,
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
                onImportText = { viewModel.importClipboardOrText(it) },
                onEmptyClipboard = {
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.add_config_clipboard_empty))
                    }
                },
                onLaunchQrScanner = { showQrScannerDialog = true },
                onPickQrImage = {
                    qrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onPickFile = {
                    fileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                },
                onCheckTelegramProxy = viewModel::checkTelegramProxy,
                onCopyTelegramProxy = { proxy ->
                    clipboard.setText(AnnotatedString(proxy.telegramDeepLink))
                    scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.server_detail_copied)) }
                },
                onOpenTelegramProxy = { proxy ->
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(proxy.telegramDeepLink))
                    runCatching { context.startActivity(intent) }.onFailure {
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(R.string.telegram_app_not_installed))
                        }
                    }
                },
                onDeleteTelegramProxy = viewModel::deleteTelegramProxy,
                modifier = Modifier.widthIn(max = 820.dp)
            )
        }
    }

    if (showAddSourceDialog) {
        AddSourceDialog(
            initialType = addSourceInitialType,
            onDismiss = { showAddSourceDialog = false },
            onAddTelegram = { ch, name, pages, limit ->
                viewModel.addTelegramSource(ch, name, pages, limit)
                showAddSourceDialog = false
            },
            onAddUrl = { url, type, name ->
                viewModel.addUrlSource(url, type, name)
                showAddSourceDialog = false
            }
        )
    }

    if (showManualImportDialog) {
        ManualImportDialog(
            singleConfigMode = manualImportSingleMode,
            onDismiss = { showManualImportDialog = false },
            onImportText = {
                viewModel.importClipboardOrText(it)
                showManualImportDialog = false
            },
            onPreviewQrPayload = {
                viewModel.previewQrPayload(it)
                showManualImportDialog = false
            },
            onPickFile = {
                showManualImportDialog = false
                fileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
            },
            onLaunchQrCamera = {
                showManualImportDialog = false
                showQrScannerDialog = true
            },
            onPickQrImage = {
                showManualImportDialog = false
                qrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        )
    }

    if (showQrScannerDialog) {
        QrScannerDialog(
            onDismiss = { showQrScannerDialog = false },
            onQrDetected = { payload ->
                showQrScannerDialog = false
                viewModel.previewQrPayload(payload)
            },
            onPickImageInstead = {
                showQrScannerDialog = false
                qrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        )
    }

    if (pendingQrPreview != null) {
        QrPreviewDialog(
            preview = pendingQrPreview!!,
            language = settings.language,
            numeralsMode = settings.numeralsMode,
            onConfirm = viewModel::confirmQrPreviewImport,
            onDismiss = viewModel::dismissQrPreview
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestingRouteScreen(
    onNavigateBack: () -> Unit,
    onRequestVpnPermission: () -> Unit = {},
    viewModel: ServersViewModel = hiltViewModel(),
    settings: UserSettings = UserSettings()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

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
                is ServersUiEvent.TestRunFailed -> snackbarHostState.showSnackbar(
                    context.getString(R.string.testing_run_failed_msg, event.message)
                )
                else -> Unit
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.servers_subtab_testing)) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("testing_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            ServersTestingTab(
                uiState = uiState,
                language = settings.language,
                numeralsMode = settings.numeralsMode,
                onStartTestAll = viewModel::startTestAll,
                onStartTestSelected = viewModel::startTestSelected,
                onStartTestUntested = viewModel::startTestUntested,
                onStartTestVisible = viewModel::startTestVisible,
                onTestSingle = viewModel::testSingleConfig,
                onPauseTests = viewModel::pauseTests,
                onResumeTests = viewModel::resumeTests,
                onStopTests = viewModel::stopTests,
                onToggleSpeedTest = viewModel::setRunStage3SpeedTest,
                onDeleteDeadConfigs = viewModel::deleteDeadConfigs,
                modifier = Modifier.widthIn(max = 820.dp)
            )
        }
    }
}

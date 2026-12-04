package com.example.ui.servers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.example.core.i18n.CalendarMode
import com.example.core.i18n.LtrText
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TestResult
import com.example.domain.model.TestStage
import com.example.domain.parser.CountryFlagDetector
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.EndpointAddressRow
import com.example.ui.components.HealthScorePill
import com.example.ui.components.LatencyBadge
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.RiskBadge
import com.example.ui.components.ServerLocationSummary
import com.example.ui.components.ServerTitleRow
import com.example.ui.components.VerificationStatusBadge
import com.example.ui.components.formatTestErrorCode
import com.example.ui.components.formatVpnError
import com.example.ui.qr.QrExportDialog
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricSmallStyle
import com.example.vpn.VpnState
import kotlinx.coroutines.launch

@Composable
fun ServerDetailRouteScreen(
    onNavigateBack: () -> Unit,
    onRequestVpnPermission: () -> Unit,
    settings: UserSettings = UserSettings(),
    viewModel: ServerDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            when (event) {
                ServerDetailEvent.NavigateBack -> onNavigateBack()
                ServerDetailEvent.RequestVpnPermission -> onRequestVpnPermission()
                is ServerDetailEvent.ConnectRejected -> {
                    snackbarHostState.showSnackbar(formatVpnError(context, event.reason))
                }
            }
        }
    }

    ServerDetailScreen(
        uiState = uiState,
        settings = settings,
        snackbarHostState = snackbarHostState,
        onNavigateBack = onNavigateBack,
        onActivateOrDisconnect = viewModel::activateOrDisconnect,
        onToggleFavorite = viewModel::toggleFavorite,
        onSetEnabled = viewModel::setEnabled,
        onUpdateRemark = viewModel::updateRemark,
        onDeleteAndClose = viewModel::deleteAndClose
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServerDetailScreen(
    uiState: ServerDetailUiState,
    settings: UserSettings,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onActivateOrDisconnect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onUpdateRemark: (String) -> Unit,
    onDeleteAndClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val language = settings.language
    val numerals = settings.numeralsMode
    val calendar = settings.calendarMode
    val appLocale = remember(language) { language.toLocale() }

    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showExportQrDialog by remember { mutableStateOf(false) }

    val config = uiState.config
    val isThisActive = config != null && when (val vpn = uiState.vpnState) {
        is VpnState.Connected -> vpn.config.id == config.id
        is VpnState.Connecting -> vpn.config.id == config.id
        is VpnState.Switching -> vpn.toConfig.id == config.id
        else -> false
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.server_detail_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("server_detail_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                },
                actions = {
                    if (config != null) {
                        IconButton(
                            onClick = onToggleFavorite,
                            modifier = Modifier.testTag("server_detail_favorite_button")
                        ) {
                            Icon(
                                imageVector = if (config.isFavorite) {
                                    Icons.Rounded.Favorite
                                } else {
                                    Icons.Rounded.FavoriteBorder
                                },
                                contentDescription = stringResource(R.string.servers_favorite_cd),
                                tint = if (config.isFavorite) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        IconButton(
                            onClick = { showRenameDialog = true },
                            modifier = Modifier.testTag("server_detail_rename_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.servers_edit_remark)
                            )
                        }
                        IconButton(
                            onClick = { showDeleteDialog = true },
                            modifier = Modifier.testTag("server_detail_delete_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = stringResource(R.string.common_delete)
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            when {
                uiState.isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
                config == null -> {
                    EmptyStateCard(
                        icon = Icons.Rounded.ErrorOutline,
                        title = stringResource(R.string.server_detail_not_found),
                        subtitle = stringResource(R.string.servers_empty_subtitle),
                        actionLabel = stringResource(R.string.common_back),
                        onAction = onNavigateBack,
                        modifier = Modifier
                            .widthIn(max = 600.dp)
                            .padding(24.dp)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp)
                            .testTag("server_detail_list"),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item {
                            SummaryActionCard(
                                config = config,
                                isThisActive = isThisActive,
                                appLocale = appLocale,
                                language = language,
                                numerals = numerals,
                                onActivateOrDisconnect = onActivateOrDisconnect,
                                onCopyUri = {
                                    clipboard.setText(AnnotatedString(config.rawUri))
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.server_detail_copied)
                                        )
                                    }
                                },
                                onExportQr = { showExportQrDialog = true }
                            )
                        }

                        item {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.server_detail_enable_in_pool),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = config.isEnabled,
                                        onCheckedChange = onSetEnabled,
                                        modifier = Modifier.testTag("server_detail_enable_switch")
                                    )
                                }
                            }
                        }

                        item {
                            TechnicalMetadataCard(
                                config = config,
                                appLocale = appLocale,
                                language = language,
                                numerals = numerals,
                                calendar = calendar
                            )
                        }

                        item {
                            Text(
                                text = stringResource(R.string.server_detail_history_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (uiState.history.isEmpty()) {
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(R.string.server_detail_history_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        } else {
                            items(
                                items = uiState.history,
                                key = { it.id }
                            ) { item ->
                                TestHistoryRowCard(
                                    result = item,
                                    language = language,
                                    numerals = numerals,
                                    calendar = calendar
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog && config != null) {
        var remark by remember(config.remark) { mutableStateOf(config.remark) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(stringResource(R.string.servers_edit_remark)) },
            text = {
                OutlinedTextField(
                    value = remark,
                    onValueChange = { remark = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.servers_remark_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateRemark(remark)
                        showRenameDialog = false
                    },
                    enabled = remark.isNotBlank()
                ) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showDeleteDialog && config != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.servers_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.servers_delete_confirm_body,
                        config.remark.ifBlank { "${config.server}:${config.port}" }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        onDeleteAndClose()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showExportQrDialog && config != null) {
        QrExportDialog(
            config = config,
            onMessage = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            },
            onDismiss = { showExportQrDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryActionCard(
    config: ProxyConfig,
    isThisActive: Boolean,
    appLocale: java.util.Locale,
    language: AppLanguage,
    numerals: NumeralsMode,
    onActivateOrDisconnect: () -> Unit,
    onCopyUri: () -> Unit,
    onExportQr: () -> Unit
) {
    val pulse = LocalPulseColors.current
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            width = if (isThisActive) 1.5.dp else 1.dp,
            color = if (isThisActive) pulse.healthy else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ServerTitleRow(config = config)
            EndpointAddressRow(
                server = config.server,
                port = config.port,
                countryName = CountryFlagDetector.displayCountryName(config.countryCode, appLocale)
            )
            ServerLocationSummary(
                config = config,
                appLocale = appLocale
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ProtocolBadge(protocol = config.protocol)
                VerificationStatusBadge(status = config.verificationStatus)
                HealthScorePill(
                    score = config.healthScore,
                    lastTestedAtMs = config.lastTestedAtMs,
                    language = language,
                    numeralsMode = numerals
                )
                config.lastLatencyMs?.let { LatencyBadge(latencyMs = it) }
                config.lastDownloadSpeedMbps?.let { mbps ->
                    val str = NumberFormatter.formatDecimal(mbps, 1, language, numerals)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "↓ " + stringResource(R.string.common_mbps, str),
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                config.lastUploadSpeedMbps?.let { mbps ->
                    val str = NumberFormatter.formatDecimal(mbps, 1, language, numerals)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "↑ " + stringResource(R.string.common_mbps, str),
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                config.packetLossPercent?.let { loss ->
                    val lossStr = NumberFormatter.formatDecimal(loss, 0, language, numerals)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.servers_packet_loss_badge, lossStr),
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                RiskBadge(riskLevel = config.riskLevel)
            }

            Button(
                onClick = onActivateOrDisconnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("server_detail_connect_button"),
                colors = if (isThisActive) {
                    ButtonDefaults.buttonColors(
                        containerColor = pulse.dangerContainer,
                        contentColor = pulse.onDangerContainer
                    )
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isThisActive) {
                        stringResource(R.string.servers_disconnect_action)
                    } else {
                        stringResource(R.string.servers_connect_action)
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyUri,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("server_detail_copy_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.server_detail_copy_uri),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onExportQr,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("server_detail_export_qr_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.server_detail_export_qr),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TechnicalMetadataCard(
    config: ProxyConfig,
    appLocale: java.util.Locale,
    language: AppLanguage,
    numerals: NumeralsMode,
    calendar: CalendarMode
) {
    val context = LocalContext.current
    val transportSummary = buildString {
        append(config.transport.wireValue.uppercase())
        append(" / ")
        append(config.security.wireValue.uppercase())
        config.flow?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
    }
    val countryName = CountryFlagDetector.displayCountryName(config.countryCode, appLocale)

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetadataRow(
                label = stringResource(R.string.server_detail_endpoint),
                value = "${config.server}:${config.port}",
                ltr = true
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MetadataRow(
                label = stringResource(R.string.server_detail_transport),
                value = transportSummary,
                ltr = true
            )
            val sniOrHost = config.sni?.takeIf { it.isNotBlank() } ?: config.host?.takeIf { it.isNotBlank() }
            if (sniOrHost != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MetadataRow(
                    label = stringResource(R.string.server_detail_tls_sni),
                    value = sniOrHost,
                    ltr = true
                )
            }
            if (config.alpn.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MetadataRow(
                    label = stringResource(R.string.server_detail_alpn),
                    value = config.alpn.joinToString(", "),
                    ltr = true
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MetadataRow(
                label = stringResource(R.string.server_detail_source),
                value = listOfNotNull(
                    config.sourceName.takeIf { it.isNotBlank() },
                    countryName
                ).joinToString(" • ").ifBlank { stringResource(R.string.common_unknown) },
                ltr = false
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MetadataRow(
                label = stringResource(R.string.server_detail_discovered),
                value = NumberFormatter.formatDateTime(config.discoveredAtMs, language, calendar, numerals),
                ltr = false
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MetadataRow(
                label = stringResource(R.string.server_detail_last_tested),
                value = config.lastTestedAtMs?.let {
                    NumberFormatter.formatRelativeTime(
                        localeAwareContext = context,
                        timestampMs = it,
                        language = language,
                        numeralsMode = numerals
                    )
                } ?: stringResource(R.string.servers_untested),
                ltr = false
            )
        }
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
    ltr: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        if (ltr) {
            LtrText(
                text = value,
                style = MonoMetricSmallStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TestHistoryRowCard(
    result: TestResult,
    language: AppLanguage,
    numerals: NumeralsMode,
    calendar: CalendarMode
) {
    val context = LocalContext.current
    val pulse = LocalPulseColors.current
    val stageLabelRes = when (result.stage) {
        TestStage.STAGE1_TCP_TLS -> R.string.server_detail_stage_1
        TestStage.STAGE2_REAL_HTTP -> R.string.server_detail_stage_2
        TestStage.STAGE3_SPEED -> R.string.server_detail_stage_3
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (result.success) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.ErrorOutline
                    },
                    contentDescription = null,
                    tint = if (result.success) pulse.healthy else pulse.danger,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = stringResource(stageLabelRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = NumberFormatter.formatDateTime(
                            result.testedAtMs,
                            language,
                            calendar,
                            numerals
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!result.success && !result.errorCode.isNullOrBlank()) {
                        Text(
                            text = formatTestErrorCode(context, result.errorCode),
                            style = MaterialTheme.typography.bodySmall,
                            color = pulse.danger
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                result.latencyMs?.let { LatencyBadge(latencyMs = it) }
                result.downloadSpeedMbps?.let { mbps ->
                    val mbpsStr = NumberFormatter.formatDecimal(mbps, 1, language, numerals)
                    LtrText(
                        text = "↓ " + stringResource(R.string.common_mbps, mbpsStr),
                        style = MonoMetricSmallStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                result.uploadSpeedMbps?.let { mbps ->
                    val mbpsStr = NumberFormatter.formatDecimal(mbps, 1, language, numerals)
                    LtrText(
                        text = "↑ " + stringResource(R.string.common_mbps, mbpsStr),
                        style = MonoMetricSmallStyle,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                result.packetLossPercent?.let { loss ->
                    val lossStr = NumberFormatter.formatDecimal(loss, 0, language, numerals)
                    LtrText(
                        text = stringResource(R.string.servers_packet_loss_badge, lossStr),
                        style = MonoMetricSmallStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

package com.example.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.BuildConfig
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.LtrText
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.parser.CountryFlagDetector
import com.example.ui.components.EndpointAddressRow
import com.example.ui.components.HealthScorePill
import com.example.ui.components.LatencyBadge
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.RiskBadge
import com.example.ui.components.ServerTitleRow
import com.example.ui.components.formatDurationHms
import com.example.ui.components.formatVpnError
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricLargeStyle
import com.example.ui.theme.MonoMetricMediumStyle
import com.example.vpn.TunnelHealthStatus
import com.example.vpn.TunnelHealthUnavailableReason
import com.example.vpn.VpnState
import com.example.worker.StartupSyncPhase
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeRouteScreen(
    onNavigateToServers: () -> Unit,
    onNavigateToServerDetail: (Long) -> Unit,
    onNavigateToSources: () -> Unit,
    onNavigateToTesting: () -> Unit,
    onNavigateToAddConfig: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onRequestVpnPermission: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            when (event) {
                HomeUiEvent.RequestVpnPermission -> onRequestVpnPermission()
                is HomeUiEvent.ActionRejected -> {
                    snackbarHostState.showSnackbar(formatVpnError(context, event.reason))
                }
            }
        }
    }

    LaunchedEffect(uiState.startupState.autoConnectPhase) {
        if (uiState.startupState.autoConnectPhase is com.example.worker.AutoConnectPhase.NeedsVpnPermission) {
            onRequestVpnPermission()
        }
    }

    // Belt-and-braces: Application.onCreate already kicks off the auto pipeline on a
    // background dispatcher, but that launch can be delayed or superseded. Calling
    // startIfNeeded() again here is safe because StartupAutomationCoordinator is
    // idempotent per session (hasTriggeredSession guard) — whichever runs first wins
    // and the other returns immediately. This guarantees entering the app always
    // starts auto-sync -> auto-test -> auto-connect to the best verified server.
    LaunchedEffect(Unit) {
        viewModel.ensureStartupAutomationStarted()
    }

    HomeScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onPrimaryConnectToggle = viewModel::onPrimaryConnectToggle,
        onSwitchToBestServer = viewModel::switchToBestServer,
        onClearManualSelection = viewModel::clearManualSelectionUseAutoBest,
        onNavigateToServers = onNavigateToServers,
        onNavigateToServerDetail = onNavigateToServerDetail,
        onNavigateToSources = onNavigateToSources,
        onNavigateToTesting = onNavigateToTesting,
        onNavigateToAddConfig = onNavigateToAddConfig,
        onNavigateToSettings = onNavigateToSettings,
        onRetryStartupSync = viewModel::retryStartupSync,
        onDismissStartupBanner = viewModel::dismissStartupBanner,
        onAcceptAutoConnectConsent = viewModel::acceptAutoConnectConsent,
        onDeclineAutoConnectConsent = viewModel::declineAutoConnectConsent,
        onTriggerAutoConnectNow = viewModel::triggerAutoConnectNow
    )
}

@OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3Api::class
)
@Composable
fun HomeScreen(
    uiState: HomeUiState,
    snackbarHostState: SnackbarHostState,
    onPrimaryConnectToggle: () -> Unit,
    onSwitchToBestServer: () -> Unit,
    onClearManualSelection: () -> Unit,
    onNavigateToServers: () -> Unit,
    onNavigateToServerDetail: (Long) -> Unit,
    onNavigateToSources: () -> Unit,
    onNavigateToTesting: () -> Unit,
    onNavigateToAddConfig: () -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onRetryStartupSync: () -> Unit = {},
    onDismissStartupBanner: () -> Unit = {},
    onAcceptAutoConnectConsent: () -> Unit = {},
    onDeclineAutoConnectConsent: () -> Unit = {},
    onTriggerAutoConnectNow: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings = uiState.settings
    val language = settings.language
    val numerals = settings.numeralsMode
    val appLocale = remember(language) { language.toLocale() }
    val pulse = LocalPulseColors.current

    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(uiState.vpnState) {
        val state = uiState.vpnState
        if (state is VpnState.Connected) {
            while (true) {
                elapsedMs = (System.currentTimeMillis() - state.connectedAtMs).coerceAtLeast(0L)
                delay(1_000L)
            }
        } else {
            elapsedMs = 0L
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
        containerColor = Color.Transparent,
        topBar = {
            // Hiddify-style top bar: app identity + version on the leading edge, and
            // real navigation actions (menu -> Proxies, + -> Add Config, gear -> Settings).
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(
                                R.string.home_version_subtitle,
                                BuildConfig.VERSION_NAME
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateToServers,
                        modifier = Modifier.testTag("home_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Menu,
                            contentDescription = stringResource(R.string.nav_servers)
                        )
                    }
                },
                actions = {
                    // The (+) button opens the Hiddify-style import / Add Config workflow.
                    IconButton(
                        onClick = onNavigateToAddConfig,
                        modifier = Modifier.testTag("home_add_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.home_add_config)
                        )
                    }
                    IconButton(
                        onClick = onNavigateToSettings,
                        modifier = Modifier.testTag("home_settings_shortcut")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.nav_settings)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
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
                    .widthIn(max = 680.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Header row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.home_title),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val healthyStr = NumberFormatter.formatInteger(
                            uiState.healthyServersCount.toLong(),
                            language,
                            numerals
                        )
                        val totalStr = NumberFormatter.formatInteger(
                            uiState.totalServersCount.toLong(),
                            language,
                            numerals
                        )
                        Text(
                            text = stringResource(R.string.home_pool_summary, healthyStr, totalStr),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val coreColor = if (uiState.isCoreAvailable) {
                        pulse.healthyContainer
                    } else {
                        pulse.dangerContainer
                    }
                    val onCoreColor = if (uiState.isCoreAvailable) {
                        pulse.onHealthyContainer
                    } else {
                        pulse.onDangerContainer
                    }
                    Surface(
                        color = coreColor,
                        contentColor = onCoreColor,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = if (uiState.isCoreAvailable) {
                                stringResource(R.string.home_core_ready, uiState.coreName)
                            } else {
                                stringResource(R.string.home_core_unavailable, uiState.coreName)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                // Hiddify-style horizontal profile / subscription card. Surfaces the
                // active repository group, live sync status, config count, and a real
                // refresh action. No invented traffic limits or expiry dates.
                ProfileSubscriptionCard(
                    syncPhase = uiState.startupState.syncPhase,
                    totalServersCount = uiState.totalServersCount,
                    enabledServersCount = uiState.enabledServersCount,
                    language = language,
                    numerals = numerals,
                    onRefresh = onRetryStartupSync,
                    onOpenSources = onNavigateToSources
                )

                // Startup Sync / Auto-Test / Auto-Connect Banner
                StartupAutomationBanner(
                    state = uiState.startupState,
                    language = language,
                    numeralsMode = numerals,
                    onRetrySync = onRetryStartupSync,
                    onDismiss = onDismissStartupBanner
                )

                // Hero Connection Status & Control Card
                HeroConnectionCard(
                    vpnState = uiState.vpnState,
                    healthStatus = uiState.healthStatus,
                    elapsedMs = elapsedMs,
                    language = language,
                    numerals = numerals,
                    reduceAnimations = uiState.settings.reduceAnimations,
                    onPrimaryConnectToggle = onPrimaryConnectToggle
                )

                // Selected Server Card
                SelectedServerCard(
                    uiState = uiState,
                    appLocale = appLocale,
                    language = language,
                    numerals = numerals,
                    onOpenDetail = onNavigateToServerDetail,
                    onSwitchToBestServer = onSwitchToBestServer,
                    onTriggerAutoConnectNow = onTriggerAutoConnectNow,
                    onNavigateToServers = onNavigateToServers,
                    onNavigateToSources = onNavigateToSources
                )

                // Connection Profile & Active Protections Card
                ConnectionProfileCard(
                    uiState = uiState,
                    onClearManualSelection = onClearManualSelection,
                    onNavigateToTesting = onNavigateToTesting
                )
            }
        }
    }

    if (uiState.startupState.autoConnectPhase is com.example.worker.AutoConnectPhase.NeedsConsent) {
        AutoConnectConsentDialog(
            onAccept = onAcceptAutoConnectConsent,
            onDecline = onDeclineAutoConnectConsent
        )
    }
}

@Composable
private fun HeroConnectionCard(
    vpnState: VpnState,
    healthStatus: TunnelHealthStatus,
    elapsedMs: Long,
    language: AppLanguage,
    numerals: NumeralsMode,
    reduceAnimations: Boolean,
    onPrimaryConnectToggle: () -> Unit
) {
    val context = LocalContext.current
    val pulse = LocalPulseColors.current

    val isConnected = vpnState is VpnState.Connected
    val isConnectingOrSwitching = vpnState is VpnState.Connecting || vpnState is VpnState.Switching
    val isKillSwitchActive = (vpnState is VpnState.Error && vpnState.killSwitchHoldingTun) ||
        (vpnState is VpnState.Switching && vpnState.killSwitchHoldingTun) ||
        (vpnState is VpnState.Connected && vpnState.killSwitchActive)

    val accentColor by animateColorAsState(
        targetValue = when (vpnState) {
            is VpnState.Connected -> pulse.healthy
            is VpnState.Connecting, is VpnState.Switching -> pulse.warning
            is VpnState.Error -> pulse.danger
            VpnState.Disconnected -> MaterialTheme.colorScheme.primary
        },
        // Reduce Animations: snap instantly instead of tweening the color transition.
        animationSpec = if (reduceAnimations) {
            snap()
        } else {
            tween(durationMillis = 300)
        },
        label = "hero_accent"
    )

    val statusText = when (vpnState) {
        is VpnState.Connected -> stringResource(R.string.home_status_connected)
        is VpnState.Connecting -> stringResource(R.string.home_status_connecting)
        is VpnState.Switching -> stringResource(R.string.home_status_switching)
        is VpnState.Error -> if (vpnState.killSwitchHoldingTun) {
            stringResource(R.string.home_status_kill_switch)
        } else {
            stringResource(R.string.home_status_error)
        }
        VpnState.Disconnected -> stringResource(R.string.home_status_disconnected)
    }

    val buttonContainerColor = when {
        isConnected || isConnectingOrSwitching -> pulse.dangerContainer
        vpnState is VpnState.Error && vpnState.killSwitchHoldingTun -> pulse.danger
        else -> MaterialTheme.colorScheme.primary
    }
    val buttonContentColor = when {
        isConnected || isConnectingOrSwitching -> pulse.onDangerContainer
        vpnState is VpnState.Error && vpnState.killSwitchHoldingTun -> Color.White
        else -> MaterialTheme.colorScheme.onPrimary
    }

    val connectedState = vpnState as? VpnState.Connected
    val speedUp = NumberFormatter.formatTechnicalSpeed(connectedState?.speedUpBps ?: 0L)
    val speedDown = NumberFormatter.formatTechnicalSpeed(connectedState?.speedDownBps ?: 0L)
    val totalUp = NumberFormatter.formatBytes(connectedState?.bytesUp ?: 0L, language, numerals)
    val totalDown = NumberFormatter.formatBytes(connectedState?.bytesDown ?: 0L, language, numerals)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_hero_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top status badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = accentColor,
                        shape = CircleShape,
                        modifier = Modifier.size(10.dp)
                    ) {}
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = accentColor
                    )
                }

                TunnelHealthChip(healthStatus = healthStatus, language = language, numerals = numerals)
            }

            if (vpnState is VpnState.Error) {
                Surface(
                    color = pulse.dangerContainer,
                    contentColor = pulse.onDangerContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = vpnState.detail?.takeIf { it.isNotBlank() }
                                ?: formatVpnError(context, vpnState.reason),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // Central Connect / Disconnect Action
            Surface(
                shape = CircleShape,
                color = accentColor.copy(alpha = 0.14f),
                modifier = Modifier.size(144.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Button(
                        onClick = onPrimaryConnectToggle,
                        modifier = Modifier
                            .size(116.dp)
                            .testTag("home_connect_button"),
                        shape = CircleShape,
                        contentPadding = PaddingValues(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = buttonContainerColor,
                            contentColor = buttonContentColor
                        )
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            if (isConnectingOrSwitching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(30.dp),
                                    strokeWidth = 3.dp,
                                    color = buttonContentColor
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PowerSettingsNew,
                                    contentDescription = if (isConnected) {
                                        stringResource(R.string.home_disconnect)
                                    } else {
                                        stringResource(R.string.home_connect)
                                    },
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = when {
                                    isConnected || isConnectingOrSwitching ||
                                        (vpnState is VpnState.Error && vpnState.killSwitchHoldingTun) ->
                                        stringResource(R.string.home_disconnect)
                                    else -> stringResource(R.string.home_connect)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Text(
                text = when {
                    isConnected -> stringResource(R.string.home_tap_to_disconnect)
                    isKillSwitchActive -> stringResource(R.string.vpn_state_kill_switch_holding)
                    else -> stringResource(R.string.home_tap_to_connect)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Live Speed & Traffic Metrics Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TelemetryTile(
                    icon = Icons.Rounded.ArrowUpward,
                    label = stringResource(R.string.home_upload_speed),
                    value = speedUp,
                    subValue = "${stringResource(R.string.home_total_uploaded)}: $totalUp",
                    modifier = Modifier.weight(1f)
                )
                TelemetryTile(
                    icon = Icons.Rounded.ArrowDownward,
                    label = stringResource(R.string.home_download_speed),
                    value = speedDown,
                    subValue = "${stringResource(R.string.home_total_downloaded)}: $totalDown",
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.home_duration),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LtrText(
                    text = formatDurationHms(elapsedMs),
                    style = MonoMetricMediumStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("home_duration_value")
                )
            }
        }
    }
}

@Composable
private fun TelemetryTile(
    icon: ImageVector,
    label: String,
    value: String,
    subValue: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            LtrText(
                text = value,
                style = MonoMetricLargeStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            LtrText(
                text = subValue,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TunnelHealthChip(
    healthStatus: TunnelHealthStatus,
    language: AppLanguage,
    numerals: NumeralsMode
) {
    val pulse = LocalPulseColors.current
    val (bg, fg, text) = when (healthStatus) {
        TunnelHealthStatus.Idle -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            stringResource(R.string.home_health_idle)
        )
        TunnelHealthStatus.Monitoring -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            stringResource(R.string.home_health_monitoring)
        )
        is TunnelHealthStatus.Healthy -> Triple(
            pulse.healthyContainer,
            pulse.onHealthyContainer,
            stringResource(R.string.home_health_healthy)
        )
        is TunnelHealthStatus.Degraded -> Triple(
            pulse.warningContainer,
            pulse.onWarningContainer,
            stringResource(
                R.string.home_health_degraded,
                NumberFormatter.formatInteger(
                    healthStatus.consecutiveFailures.toLong(),
                    language,
                    numerals
                )
            )
        )
        is TunnelHealthStatus.Unavailable -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            when (healthStatus.reason) {
                TunnelHealthUnavailableReason.SPLIT_TUNNEL_EXCLUDES_APP ->
                    stringResource(R.string.home_health_unavailable_split)
            }
        )
    }

    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.testTag("home_tunnel_health_chip")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.HealthAndSafety,
                contentDescription = stringResource(R.string.home_tunnel_health),
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedServerCard(
    uiState: HomeUiState,
    appLocale: java.util.Locale,
    language: AppLanguage,
    numerals: NumeralsMode,
    onOpenDetail: (Long) -> Unit,
    onSwitchToBestServer: () -> Unit,
    onTriggerAutoConnectNow: () -> Unit,
    onNavigateToServers: () -> Unit,
    onNavigateToSources: () -> Unit
) {
    val server = uiState.selectedServer
    val scoredBest = uiState.bestScoredCandidate
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_selected_server_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (server != null) {
                        Modifier.clickable { onOpenDetail(server.id) }
                    } else {
                        Modifier
                    }
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.home_selected_server),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                if (scoredBest != null) {
                    val scoreStr = NumberFormatter.formatInteger(
                        scoredBest.compositeScore.toLong(),
                        language,
                        numerals
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.home_best_score_chip, scoreStr),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (server == null) {
                Text(
                    text = stringResource(R.string.home_no_server_selected),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.home_no_servers_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = onNavigateToSources,
                    modifier = Modifier.testTag("home_go_to_sources_button")
                ) {
                    Text(stringResource(R.string.home_go_to_sources))
                }
            } else {
                ServerTitleRow(config = server)
                EndpointAddressRow(
                    server = server.server,
                    port = server.port,
                    countryName = CountryFlagDetector.displayCountryName(
                        server.exitCountryCode ?: server.hostCountryCode ?: server.countryCode,
                        appLocale
                    ) ?: stringResource(R.string.common_unknown)
                )
                if (scoredBest != null && scoredBest.config.id == server.id && scoredBest.reasonSummary.isNotBlank()) {
                    LtrText(
                        text = scoredBest.reasonSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProtocolBadge(protocol = server.protocol)
                    com.example.ui.components.VerificationStatusBadge(status = server.verificationStatus)
                    HealthScorePill(
                        score = server.healthScore,
                        lastTestedAtMs = server.lastTestedAtMs,
                        language = language,
                        numeralsMode = numerals
                    )
                    server.lastLatencyMs?.let { LatencyBadge(latencyMs = it) }
                    RiskBadge(riskLevel = server.riskLevel)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSwitchToBestServer,
                        enabled = uiState.bestAvailableServer != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_switch_best_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.home_switch_best),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onNavigateToServers,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_browse_servers_button")
                    ) {
                        Text(
                            text = stringResource(R.string.home_browse_servers),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (uiState.settings.autoConnectEnabled && uiState.bestAvailableServer != null) {
                    OutlinedButton(
                        onClick = onTriggerAutoConnectNow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_auto_connect_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.home_connect_best_auto),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionProfileCard(
    uiState: HomeUiState,
    onClearManualSelection: () -> Unit,
    onNavigateToTesting: () -> Unit
) {
    val settings = uiState.settings
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.home_connection_mode),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (uiState.isManualServerSelected) {
                                stringResource(R.string.home_mode_manual)
                            } else {
                                stringResource(R.string.home_mode_auto_best)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (uiState.isManualServerSelected) {
                    TextButton(onClick = onClearManualSelection) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.home_mode_use_auto_best))
                    }
                } else {
                    TextButton(
                        onClick = onNavigateToTesting,
                        modifier = Modifier.testTag("home_quick_test_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.nav_testing))
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProfileStatusPill(
                    icon = Icons.Rounded.SwapHoriz,
                    label = if (settings.autoSwitchEnabled) {
                        stringResource(R.string.home_auto_switch_on)
                    } else {
                        stringResource(R.string.home_auto_switch_off)
                    },
                    active = settings.autoSwitchEnabled
                )
                ProfileStatusPill(
                    icon = Icons.Rounded.Shield,
                    label = if (settings.killSwitchEnabled) {
                        stringResource(R.string.home_kill_switch_on)
                    } else {
                        stringResource(R.string.home_kill_switch_off)
                    },
                    active = settings.killSwitchEnabled
                )
                ProfileStatusPill(
                    icon = Icons.Rounded.Dns,
                    label = "${stringResource(R.string.home_dns_leak_guard)}: " + if (settings.dnsLeakPrevention) {
                        stringResource(R.string.common_enabled)
                    } else {
                        stringResource(R.string.common_disabled)
                    },
                    active = settings.dnsLeakPrevention
                )
            }
        }
    }
}

@Composable
private fun ProfileStatusPill(
    icon: ImageVector,
    label: String,
    active: Boolean
) {
    Surface(
        color = if (active) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (active) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = if (active) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * Hiddify-inspired horizontal profile / subscription card.
 *
 * Shows the live repository-group sync state and the number of available
 * configurations — all from real state. Deliberately does NOT render
 * subscription traffic limits or expiry dates because sing-box/libbox exposes
 * no such data; inventing them would be misleading.
 */
@Composable
private fun ProfileSubscriptionCard(
    syncPhase: StartupSyncPhase,
    totalServersCount: Int,
    enabledServersCount: Int,
    language: AppLanguage,
    numerals: NumeralsMode,
    onRefresh: () -> Unit,
    onOpenSources: () -> Unit
) {
    val (statusText, isSyncing) = when (syncPhase) {
        StartupSyncPhase.Idle ->
            stringResource(R.string.profile_sync_idle) to false
        StartupSyncPhase.Preparing,
        StartupSyncPhase.CheckingConnection ->
            stringResource(R.string.profile_sync_preparing) to true
        StartupSyncPhase.WaitingForNetwork ->
            stringResource(R.string.profile_sync_waiting_network) to false
        is StartupSyncPhase.SynchronizingSources ->
            stringResource(
                R.string.profile_sync_sources,
                NumberFormatter.formatInteger(syncPhase.completed.toLong(), language, numerals),
                NumberFormatter.formatInteger(syncPhase.total.toLong(), language, numerals)
            ) to true
        is StartupSyncPhase.Completed,
        is StartupSyncPhase.PartiallyCompleted ->
            stringResource(R.string.profile_sync_completed) to false
        is StartupSyncPhase.Failed ->
            stringResource(R.string.profile_sync_failed) to false
    }

    val totalStr = NumberFormatter.formatInteger(totalServersCount.toLong(), language, numerals)
    val enabledStr = NumberFormatter.formatInteger(enabledServersCount.toLong(), language, numerals)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_profile_card")
            .clickable { onOpenSources() },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Dns,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.profile_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSyncing) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.profile_config_count, totalStr, enabledStr),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onRefresh,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("home_profile_refresh")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.profile_refresh),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

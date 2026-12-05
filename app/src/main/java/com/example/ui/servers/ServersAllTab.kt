package com.example.ui.servers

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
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
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricSmallStyle
import com.example.vpn.VpnState
import java.util.Locale

@Composable
fun ServersAllTab(
    uiState: ServersUiState,
    appLocale: Locale,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onSearchQueryChange: (String) -> Unit,
    onSortByChange: (ServerSortBy) -> Unit,
    onHealthFilterChange: (ServerHealthFilter) -> Unit,
    onProtocolFilterChange: (ProxyProtocol?) -> Unit,
    onCountryFilterChange: (String?) -> Unit,
    onMaxPingChange: (Int?) -> Unit,
    onClearAllFilters: () -> Unit,
    onOpenServerDetail: (Long) -> Unit,
    onActivateServer: (ProxyConfig) -> Unit,
    onTestSingle: (ProxyConfig) -> Unit,
    onSelectPreferred: (ProxyConfig) -> Unit,
    onToggleFavorite: (ProxyConfig) -> Unit,
    onToggleEnabled: (ProxyConfig) -> Unit,
    onRequestRename: (ProxyConfig) -> Unit,
    onRequestExportQr: (ProxyConfig) -> Unit,
    onCopyUri: (ProxyConfig) -> Unit,
    onRequestDelete: (ProxyConfig) -> Unit,
    onOpenSourcesTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showSortMenu by remember { mutableStateOf(false) }
    var showProtocolMenu by remember { mutableStateOf(false) }
    var showCountryMenu by remember { mutableStateOf(false) }
    var showPingMenu by remember { mutableStateOf(false) }

    val activeSessionId = when (val vpn = uiState.vpnState) {
        is VpnState.Connected -> vpn.config.id
        is VpnState.Connecting -> vpn.config.id
        is VpnState.Switching -> vpn.toConfig.id
        else -> null
    }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("servers_search_input"),
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(R.string.servers_search_hint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (uiState.searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier.testTag("servers_search_clear_button")
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.common_clear))
                    }
                }
            },
            shape = RoundedCornerShape(14.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(ServerHealthFilter.entries) { filter ->
                val labelRes = when (filter) {
                    ServerHealthFilter.ALL -> R.string.servers_filter_all
                    ServerHealthFilter.WORKING -> R.string.servers_filter_working
                    ServerHealthFilter.FAILED -> R.string.servers_filter_failed
                    ServerHealthFilter.UNTESTED -> R.string.servers_filter_untested
                    ServerHealthFilter.COMPATIBLE_ONLY -> R.string.servers_filter_compatible
                    ServerHealthFilter.FAVORITES -> R.string.servers_filter_favorites
                    ServerHealthFilter.ENABLED_ONLY -> R.string.servers_filter_enabled
                }
                FilterChip(
                    selected = uiState.healthFilter == filter,
                    onClick = { onHealthFilterChange(filter) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier.testTag("servers_filter_${filter.name.lowercase()}")
                )
            }

            item {
                Box {
                    FilterChip(
                        selected = uiState.protocolFilter != null,
                        onClick = { showProtocolMenu = true },
                        leadingIcon = {
                            Icon(Icons.Rounded.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = {
                            Text(
                                uiState.protocolFilter?.badgeLabel
                                    ?: stringResource(R.string.servers_filter_all_protocols)
                            )
                        },
                        modifier = Modifier.testTag("servers_protocol_filter_button")
                    )
                    DropdownMenu(expanded = showProtocolMenu, onDismissRequest = { showProtocolMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.servers_filter_all_protocols)) },
                            onClick = {
                                onProtocolFilterChange(null)
                                showProtocolMenu = false
                            }
                        )
                        ProxyProtocol.entries.forEach { protocol ->
                            DropdownMenuItem(
                                text = { Text(protocol.badgeLabel) },
                                onClick = {
                                    onProtocolFilterChange(protocol)
                                    showProtocolMenu = false
                                }
                            )
                        }
                    }
                }
            }

            item {
                Box {
                    val countryLabel = when (val cf = uiState.countryFilter) {
                        null -> stringResource(R.string.servers_filter_all_countries)
                        "UN" -> stringResource(R.string.common_unknown)
                        else -> CountryFlagDetector.displayCountryName(cf, appLocale) ?: cf
                    }
                    FilterChip(
                        selected = uiState.countryFilter != null,
                        onClick = { showCountryMenu = true },
                        leadingIcon = {
                            Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(countryLabel) },
                        modifier = Modifier.testTag("servers_country_filter_button")
                    )
                    DropdownMenu(expanded = showCountryMenu, onDismissRequest = { showCountryMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.servers_filter_all_countries)) },
                            onClick = {
                                onCountryFilterChange(null)
                                showCountryMenu = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_unknown)) },
                            onClick = {
                                onCountryFilterChange("UN")
                                showCountryMenu = false
                            }
                        )
                        uiState.availableCountryCodes.forEach { code ->
                            val flag = CountryFlagDetector.flagForCountryCode(code).orEmpty()
                            val name = CountryFlagDetector.displayCountryName(code, appLocale) ?: code
                            DropdownMenuItem(
                                text = { Text("$flag $name".trim()) },
                                onClick = {
                                    onCountryFilterChange(code)
                                    showCountryMenu = false
                                }
                            )
                        }
                    }
                }
            }

            item {
                Box {
                    val pingLabel = uiState.maxPingMs?.let {
                        stringResource(
                            R.string.servers_filter_max_ping_value,
                            NumberFormatter.formatInteger(it.toLong(), language, numeralsMode)
                        )
                    } ?: stringResource(R.string.servers_filter_max_ping_any)
                    FilterChip(
                        selected = uiState.maxPingMs != null,
                        onClick = { showPingMenu = true },
                        leadingIcon = {
                            Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(pingLabel) },
                        modifier = Modifier.testTag("servers_ping_filter_button")
                    )
                    DropdownMenu(expanded = showPingMenu, onDismissRequest = { showPingMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.servers_filter_max_ping_any)) },
                            onClick = {
                                onMaxPingChange(null)
                                showPingMenu = false
                            }
                        )
                        listOf(250, 500, 1000, 2000).forEach { cap ->
                            val str = NumberFormatter.formatInteger(cap.toLong(), language, numeralsMode)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.servers_filter_max_ping_value, str)) },
                                onClick = {
                                    onMaxPingChange(cap)
                                    showPingMenu = false
                                }
                            )
                        }
                    }
                }
            }

            item {
                Box {
                    FilterChip(
                        selected = false,
                        onClick = { showSortMenu = true },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = {
                            Text("${stringResource(R.string.servers_sort_label)}: ${stringResource(sortLabelRes(uiState.sortBy))}")
                        },
                        modifier = Modifier.testTag("servers_sort_button")
                    )
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        ServerSortBy.entries.forEach { sortOption ->
                            DropdownMenuItem(
                                text = { Text(stringResource(sortLabelRes(sortOption))) },
                                onClick = {
                                    onSortByChange(sortOption)
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (uiState.allConfigs.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Dns,
                    title = stringResource(R.string.servers_empty_title),
                    subtitle = stringResource(R.string.servers_empty_subtitle),
                    actionLabel = stringResource(R.string.home_go_to_sources),
                    onAction = onOpenSourcesTab,
                    modifier = Modifier.padding(top = 20.dp)
                )
            }
        } else if (uiState.filteredConfigs.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                EmptyStateCard(
                    icon = Icons.Rounded.SearchOff,
                    title = stringResource(R.string.servers_no_matches),
                    subtitle = uiState.searchQuery.ifBlank { stringResource(R.string.servers_filter_all) },
                    actionLabel = stringResource(R.string.common_clear),
                    onAction = onClearAllFilters,
                    modifier = Modifier.padding(top = 20.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("servers_list"),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // AUTO — Best Server: surfaces the existing automatic best-server
                // selection engine. The top entry of the COMPOSITE_BEST-sorted list
                // is the ranked winner; tapping it activates that real config via
                // the normal activation path (no separate ranking algorithm).
                val autoBest = uiState.filteredConfigs.firstOrNull()
                item(key = "auto_best_server") {
                    AutoBestServerCard(
                        config = autoBest,
                        compositeScore = autoBest?.let {
                            uiState.compositeScoresById[it.id]
                        },
                        isActiveSession = autoBest != null &&
                            activeSessionId == autoBest.id,
                        language = language,
                        appLocale = appLocale,
                        numeralsMode = numeralsMode,
                        onSelect = { cfg -> onActivateServer(cfg) }
                    )
                }
                items(
                    items = uiState.filteredConfigs,
                    key = { it.id }
                ) { config ->
                    ServerListCard(
                        config = config,
                        compositeScore = uiState.compositeScoresById[config.id],
                        isActiveSession = activeSessionId == config.id,
                        isPreferred = uiState.selectedConfigId == config.id,
                        appLocale = appLocale,
                        language = language,
                        numeralsMode = numeralsMode,
                        onOpenDetail = { onOpenServerDetail(config.id) },
                        onActivate = { onActivateServer(config) },
                        onTestSingle = { onTestSingle(config) },
                        onSelectPreferred = { onSelectPreferred(config) },
                        onToggleFavorite = { onToggleFavorite(config) },
                        onToggleEnabled = { onToggleEnabled(config) },
                        onRequestRename = { onRequestRename(config) },
                        onRequestExportQr = { onRequestExportQr(config) },
                        onCopyUri = { onCopyUri(config) },
                        onRequestDelete = { onRequestDelete(config) }
                    )
                }
            }
        }
    }
}

private fun sortLabelRes(sortBy: ServerSortBy): Int = when (sortBy) {
    ServerSortBy.COMPOSITE_BEST -> R.string.servers_sort_best
    ServerSortBy.HEALTH -> R.string.servers_sort_health
    ServerSortBy.LATENCY -> R.string.servers_sort_latency
    ServerSortBy.DOWNLOAD_SPEED -> R.string.servers_sort_download
    ServerSortBy.UPLOAD_SPEED -> R.string.servers_sort_upload
    ServerSortBy.COUNTRY -> R.string.servers_sort_country
    ServerSortBy.PROTOCOL -> R.string.servers_sort_protocol
    ServerSortBy.LAST_TESTED -> R.string.servers_sort_last_tested
    ServerSortBy.NEWEST -> R.string.servers_sort_newest
}

/**
 * Hiddify-style "AUTO — Best Server" entry shown as the first item of the
 * servers list. It surfaces the top-ranked config from the existing composite
 * scoring engine (no separate ranking logic) and activates that real config
 * through the standard activation path.
 */
@Composable
private fun AutoBestServerCard(
    config: ProxyConfig?,
    compositeScore: Int?,
    isActiveSession: Boolean,
    language: AppLanguage,
    appLocale: Locale,
    numeralsMode: NumeralsMode,
    onSelect: (ProxyConfig) -> Unit
) {
    val pulse = LocalPulseColors.current
    val enabled = config != null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("servers_auto_best")
            .then(
                if (enabled) {
                    Modifier.clickable { onSelect(config) }
                } else {
                    Modifier
                }
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (isActiveSession) {
                pulse.healthyContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
        ),
        border = BorderStroke(
            1.dp,
            if (isActiveSession) pulse.healthy else MaterialTheme.colorScheme.primary
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = if (isActiveSession) pulse.healthy else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.servers_auto_best_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (config != null) {
                        val country = CountryFlagDetector.displayCountryName(
                            config.exitCountryCode ?: config.hostCountryCode
                                ?: config.countryCode,
                            appLocale
                        ) ?: stringResource(R.string.servers_unknown_country)
                        val flag = CountryFlagDetector.flagForCountryCode(
                            config.exitCountryCode ?: config.hostCountryCode
                                ?: config.countryCode
                        ).orEmpty()
                        val latency = config.lastLatencyMs?.let {
                            NumberFormatter.formatInteger(it.toLong(), language, numeralsMode) + "ms"
                        } ?: stringResource(R.string.servers_latency_unknown)
                        "$flag $country • ${config.protocol} • $latency"
                    } else {
                        stringResource(R.string.servers_auto_best_empty)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (config != null && compositeScore != null) {
                LatencyBadge(latencyMs = config.lastLatencyMs ?: Int.MAX_VALUE)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerListCard(
    config: ProxyConfig,
    compositeScore: Int?,
    isActiveSession: Boolean,
    isPreferred: Boolean,
    appLocale: Locale,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onOpenDetail: () -> Unit,
    onActivate: () -> Unit,
    onTestSingle: () -> Unit,
    onSelectPreferred: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestExportQr: () -> Unit,
    onCopyUri: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val pulse = LocalPulseColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val borderStroke = when {
        isActiveSession -> BorderStroke(1.5.dp, pulse.healthy)
        isPreferred -> BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .testTag("server_card_${config.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = borderStroke
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ServerTitleRow(config = config, modifier = Modifier.weight(1f, fill = false))
                    if (isActiveSession) {
                        Surface(
                            color = pulse.healthyContainer,
                            contentColor = pulse.onHealthyContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.servers_active_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else if (isPreferred) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.servers_preferred_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTestSingle,
                        modifier = Modifier.testTag("server_test_${config.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.servers_test_one_cd),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.testTag("server_fav_${config.id}")
                    ) {
                        Icon(
                            imageVector = if (config.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = stringResource(R.string.servers_favorite_cd),
                            tint = if (config.isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.testTag("server_more_${config.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.servers_more_cd)
                            )
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.servers_details_cd)) },
                                onClick = { menuExpanded = false; onOpenDetail() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.server_detail_export_qr)) },
                                onClick = { menuExpanded = false; onRequestExportQr() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.server_detail_copy_uri)) },
                                onClick = { menuExpanded = false; onCopyUri() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.server_detail_set_preferred)) },
                                onClick = { menuExpanded = false; onSelectPreferred() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.servers_edit_remark)) },
                                onClick = { menuExpanded = false; onRequestRename() }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (config.isEnabled) stringResource(R.string.common_disabled)
                                        else stringResource(R.string.common_enabled)
                                    )
                                },
                                onClick = { menuExpanded = false; onToggleEnabled() }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.common_delete),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = { menuExpanded = false; onRequestDelete() }
                            )
                        }
                    }
                }
            }

            EndpointAddressRow(
                server = config.server,
                port = config.port,
                countryName = CountryFlagDetector.displayCountryName(
                    config.exitCountryCode ?: config.hostCountryCode ?: config.countryCode,
                    appLocale
                ) ?: stringResource(R.string.common_unknown)
            )
            ServerLocationSummary(config = config, appLocale = appLocale)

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
                    numeralsMode = numeralsMode
                )
                config.lastLatencyMs?.let { LatencyBadge(latencyMs = it) }
                config.lastDownloadSpeedMbps?.let { down ->
                    val downStr = NumberFormatter.formatDecimal(down, 1, language, numeralsMode)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "↓ ${stringResource(R.string.common_mbps, downStr)}",
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                config.lastUploadSpeedMbps?.let { up ->
                    val upStr = NumberFormatter.formatDecimal(up, 1, language, numeralsMode)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "↑ ${stringResource(R.string.common_mbps, upStr)}",
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                config.packetLossPercent?.let { loss ->
                    val lossStr = NumberFormatter.formatDecimal(loss, 0, language, numeralsMode)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = stringResource(R.string.servers_packet_loss_badge, lossStr),
                            style = MonoMetricSmallStyle,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                if (compositeScore != null && config.lastTestedAtMs != null) {
                    val cStr = NumberFormatter.formatInteger(compositeScore.toLong(), language, numeralsMode)
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = stringResource(R.string.home_best_score_chip, cStr),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                RiskBadge(riskLevel = config.riskLevel)
                if (!config.isEnabled) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = stringResource(R.string.servers_disabled_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = config.sourceName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (isActiveSession) {
                    FilledTonalButton(
                        onClick = onOpenDetail,
                        modifier = Modifier.testTag("server_connect_${config.id}")
                    ) {
                        Text(stringResource(R.string.servers_details_cd))
                    }
                } else {
                    Button(
                        onClick = onActivate,
                        modifier = Modifier.testTag("server_connect_${config.id}")
                    ) {
                        Text(stringResource(R.string.servers_connect_action))
                    }
                }
            }
        }
    }
}

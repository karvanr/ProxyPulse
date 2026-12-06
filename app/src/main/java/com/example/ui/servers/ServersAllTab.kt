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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.core.i18n.LtrText
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.VerificationStatus
import com.example.domain.parser.CountryFlagDetector
import com.example.domain.testing.TestProgress
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.LatencyBadge
import com.example.ui.components.ServerTitleRow
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricSmallStyle
import com.example.vpn.VpnState
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServersAllTab(
    uiState: ServersUiState,
    appLocale: Locale,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onSearchQueryChange: (String) -> Unit,
    onHealthFilterChange: (ServerHealthFilter) -> Unit,
    onProtocolFilterChange: (ProxyProtocol?) -> Unit,
    onCountryFilterChange: (String?) -> Unit,
    onMaxPingChange: (Int?) -> Unit,
    onClearAllFilters: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onOpenServerDetail: (Long) -> Unit,
    onActivateServer: (ProxyConfig) -> Unit,
    onActivateAutoBest: () -> Unit,
    onTestSingleDelay: (ProxyConfig) -> Unit,
    onTestSingleSpeed: (ProxyConfig) -> Unit,
    onSelectPreferred: (ProxyConfig) -> Unit,
    onToggleFavorite: (ProxyConfig) -> Unit,
    onToggleEnabled: (ProxyConfig) -> Unit,
    onRequestRename: (ProxyConfig) -> Unit,
    onRequestExportQr: (ProxyConfig) -> Unit,
    onCopyUri: (ProxyConfig) -> Unit,
    onRequestDelete: (ProxyConfig) -> Unit,
    onOpenRepositories: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSessionId = when (val vpn = uiState.vpnState) {
        is VpnState.Connected -> vpn.config.id
        is VpnState.Connecting -> vpn.config.id
        is VpnState.Switching -> vpn.toConfig.id
        else -> null
    }
    val isTestingActive = uiState.testProgress is TestProgress.CheckingBaseline ||
        uiState.testProgress is TestProgress.Running

    val activeFilterCount = listOf(
        uiState.healthFilter != ServerHealthFilter.ALL,
        uiState.protocolFilter != null,
        uiState.countryFilter != null,
        uiState.maxPingMs != null,
        uiState.sortBy != ServerSortBy.COMPOSITE_BEST
    ).count { it }

    Column(modifier = modifier.fillMaxSize()) {
        // Compact Search Bar + Single Filter & Sort Trigger
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .weight(1f)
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

            FilledTonalIconButton(
                onClick = onOpenFilterSheet,
                modifier = Modifier
                    .size(52.dp)
                    .testTag("servers_open_filter_sheet_button")
            ) {
                BadgedBox(
                    badge = {
                        if (activeFilterCount > 0) {
                            Badge {
                                Text(
                                    NumberFormatter.formatInteger(
                                        activeFilterCount.toLong(),
                                        language,
                                        numeralsMode
                                    )
                                )
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FilterList,
                        contentDescription = stringResource(R.string.servers_filter_cd)
                    )
                }
            }
        }

        // Active Filter Summary Strip (only visible when non-default filters/sort are applied)
        if (activeFilterCount > 0) {
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (uiState.healthFilter != ServerHealthFilter.ALL) {
                    InputChip(
                        selected = true,
                        onClick = { onHealthFilterChange(ServerHealthFilter.ALL) },
                        label = { Text(stringResource(healthFilterLabelRes(uiState.healthFilter))) },
                        trailingIcon = { Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
                uiState.protocolFilter?.let { proto ->
                    InputChip(
                        selected = true,
                        onClick = { onProtocolFilterChange(null) },
                        label = { Text(proto.badgeLabel) },
                        trailingIcon = { Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
                uiState.countryFilter?.let { cf ->
                    val label = if (cf == "UN") {
                        stringResource(R.string.common_unknown)
                    } else {
                        CountryFlagDetector.displayCountryName(cf, appLocale) ?: cf
                    }
                    InputChip(
                        selected = true,
                        onClick = { onCountryFilterChange(null) },
                        label = { Text(label) },
                        trailingIcon = { Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
                uiState.maxPingMs?.let { cap ->
                    val str = NumberFormatter.formatInteger(cap.toLong(), language, numeralsMode)
                    InputChip(
                        selected = true,
                        onClick = { onMaxPingChange(null) },
                        label = { Text(stringResource(R.string.servers_filter_max_ping_value, str)) },
                        trailingIcon = { Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
                if (uiState.sortBy != ServerSortBy.COMPOSITE_BEST) {
                    InputChip(
                        selected = false,
                        onClick = onOpenFilterSheet,
                        label = {
                            Text("${stringResource(R.string.servers_sort_label)}: ${stringResource(serverSortLabelRes(uiState.sortBy))}")
                        }
                    )
                }
                TextButton(
                    onClick = onClearAllFilters,
                    modifier = Modifier.testTag("servers_active_filters_clear")
                ) {
                    Text(stringResource(R.string.common_clear))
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
                    onAction = onOpenRepositories,
                    modifier = Modifier.padding(top = 16.dp)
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
                    modifier = Modifier.padding(top = 16.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("servers_list"),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                item(key = "auto_best_pinned_row") {
                    AutoBestServerRow(
                        bestCandidate = uiState.bestCandidate,
                        bestScore = uiState.bestCandidate?.let { uiState.compositeScoresById[it.id] },
                        isAutoModeActive = uiState.settings.activeConfigId == null,
                        language = language,
                        numeralsMode = numeralsMode,
                        onClick = onActivateAutoBest
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = uiState.filteredConfigs,
                    key = { _, cfg -> cfg.id }
                ) { index, config ->
                    CompactServerRow(
                        config = config,
                        compositeScore = uiState.compositeScoresById[config.id],
                        isActiveSession = activeSessionId == config.id,
                        isPreferred = uiState.selectedConfigId == config.id,
                        isTestingActive = isTestingActive,
                        language = language,
                        numeralsMode = numeralsMode,
                        onActivate = { onActivateServer(config) },
                        onOpenDetail = { onOpenServerDetail(config.id) },
                        onTestDelay = { onTestSingleDelay(config) },
                        onSpeedTest = { onTestSingleSpeed(config) },
                        onSelectPreferred = { onSelectPreferred(config) },
                        onToggleFavorite = { onToggleFavorite(config) },
                        onToggleEnabled = { onToggleEnabled(config) },
                        onRequestRename = { onRequestRename(config) },
                        onRequestExportQr = { onRequestExportQr(config) },
                        onCopyUri = { onCopyUri(config) },
                        onRequestDelete = { onRequestDelete(config) }
                    )
                    if (index < uiState.filteredConfigs.lastIndex) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoBestServerRow(
    bestCandidate: ProxyConfig?,
    bestScore: Int?,
    isAutoModeActive: Boolean,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onClick: () -> Unit
) {
    val pulse = LocalPulseColors.current
    val border = if (isAutoModeActive) {
        BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .testTag("servers_auto_best_row"),
        shape = RoundedCornerShape(14.dp),
        color = if (isAutoModeActive) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = border
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.servers_auto_best_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = if (bestCandidate != null) {
                    val flag = bestCandidate.countryFlag?.takeIf { it.isNotBlank() }?.let { "$it " }.orEmpty()
                    val name = bestCandidate.remark.ifBlank { "${bestCandidate.server}:${bestCandidate.port}" }
                    val scorePart = if (bestScore != null && bestCandidate.lastTestedAtMs != null) {
                        val sStr = NumberFormatter.formatInteger(bestScore.toLong(), language, numeralsMode)
                        " • ${stringResource(R.string.servers_auto_best_score, sStr)}"
                    } else {
                        ""
                    }
                    "$flag$name$scorePart"
                } else {
                    stringResource(R.string.servers_auto_best_subtitle_none)
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (bestCandidate?.lastLatencyMs != null) {
                LatencyBadge(latencyMs = bestCandidate.lastLatencyMs)
            } else {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    tint = pulse.healthy,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CompactServerRow(
    config: ProxyConfig,
    compositeScore: Int?,
    isActiveSession: Boolean,
    isPreferred: Boolean,
    isTestingActive: Boolean,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onActivate: () -> Unit,
    onOpenDetail: () -> Unit,
    onTestDelay: () -> Unit,
    onSpeedTest: () -> Unit,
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

    val rowContainerColor = when {
        isActiveSession -> pulse.healthyContainer.copy(alpha = 0.35f)
        isPreferred -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        else -> MaterialTheme.colorScheme.surface
    }
    val rowBorder = when {
        isActiveSession -> BorderStroke(1.2.dp, pulse.healthy)
        isPreferred -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        else -> null
    }

    val countryPrefix = config.exitCountryCode ?: config.hostCountryCode ?: config.countryCode
    val speedPart = config.lastDownloadSpeedMbps?.let { down ->
        val dStr = NumberFormatter.formatDecimal(down, 1, language, numeralsMode)
        " • ↓ ${stringResource(R.string.common_mbps, dStr)}"
    }.orEmpty()
    val scorePart = if (compositeScore != null && config.lastTestedAtMs != null) {
        val sStr = NumberFormatter.formatInteger(compositeScore.toLong(), language, numeralsMode)
        " • ${stringResource(R.string.servers_auto_best_score, sStr)}"
    } else {
        ""
    }
    val metadataLine = buildString {
        if (!countryPrefix.isNullOrBlank()) {
            append(countryPrefix)
            append(" • ")
        }
        append(config.protocol.badgeLabel)
        append(" • ")
        append(config.server)
        append(":")
        append(config.port)
        append(speedPart)
        append(scorePart)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onActivate)
            .testTag("server_card_${config.id}"),
        color = rowContainerColor,
        border = rowBorder,
        shape = if (rowBorder != null) RoundedCornerShape(10.dp) else RoundedCornerShape(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ServerTitleRow(
                        config = config,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (config.isFavorite) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    if (isActiveSession) {
                        Surface(
                            color = pulse.healthyContainer,
                            contentColor = pulse.onHealthyContainer,
                            shape = RoundedCornerShape(5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.servers_active_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    } else if (!config.isEnabled) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.servers_disabled_tag),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                LtrText(
                    text = metadataLine,
                    style = MonoMetricSmallStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Right-side Latency / Status
            val latency = config.lastLatencyMs
            if (latency != null && latency > 0) {
                LatencyBadge(latencyMs = latency)
            } else if (config.verificationStatus == VerificationStatus.FAILED || config.consecutiveFailures > 0) {
                Text(
                    text = stringResource(R.string.testing_status_failed),
                    style = MaterialTheme.typography.labelSmall,
                    color = pulse.danger,
                    fontWeight = FontWeight.SemiBold
                )
            } else {
                Text(
                    text = stringResource(R.string.servers_untested),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Single 3-dot Contextual Menu (48dp+ touch target)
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
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (isActiveSession) {
                                    stringResource(R.string.servers_details_cd)
                                } else {
                                    stringResource(R.string.servers_connect_action)
                                }
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            if (isActiveSession) onOpenDetail() else onActivate()
                        },
                        modifier = Modifier.testTag("server_connect_${config.id}")
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servers_details_cd)) },
                        onClick = { menuExpanded = false; onOpenDetail() },
                        modifier = Modifier.testTag("server_detail_menu_${config.id}")
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servers_menu_test_delay)) },
                        enabled = !isTestingActive,
                        onClick = { menuExpanded = false; onTestDelay() },
                        modifier = Modifier.testTag("server_test_${config.id}")
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servers_menu_speed_test)) },
                        enabled = !isTestingActive,
                        onClick = { menuExpanded = false; onSpeedTest() },
                        modifier = Modifier.testTag("server_speed_test_${config.id}")
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servers_favorite_cd)) },
                        onClick = { menuExpanded = false; onToggleFavorite() },
                        modifier = Modifier.testTag("server_fav_${config.id}")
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
                        text = { Text(stringResource(R.string.server_detail_copy_uri)) },
                        onClick = { menuExpanded = false; onCopyUri() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.server_detail_export_qr)) },
                        onClick = { menuExpanded = false; onRequestExportQr() }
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
}

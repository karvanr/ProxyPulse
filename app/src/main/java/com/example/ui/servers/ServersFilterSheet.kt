package com.example.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.model.ProxyProtocol
import com.example.domain.parser.CountryFlagDetector
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServersFilterSheet(
    uiState: ServersUiState,
    appLocale: Locale,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onSortByChange: (ServerSortBy) -> Unit,
    onHealthFilterChange: (ServerHealthFilter) -> Unit,
    onProtocolFilterChange: (ProxyProtocol?) -> Unit,
    onCountryFilterChange: (String?) -> Unit,
    onMaxPingChange: (Int?) -> Unit,
    onResolveMissingCountries: () -> Unit,
    onClearAllFilters: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("servers_filter_sort_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.servers_filter_sort_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                TextButton(
                    onClick = onClearAllFilters,
                    modifier = Modifier.testTag("servers_clear_filters_btn")
                ) {
                    Text(stringResource(R.string.servers_filter_clear_all))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = stringResource(R.string.servers_filter_status),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ServerHealthFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = uiState.healthFilter == filter,
                        onClick = { onHealthFilterChange(filter) },
                        label = { Text(stringResource(healthFilterLabelRes(filter))) },
                        modifier = Modifier.testTag("servers_filter_${filter.name.lowercase()}")
                    )
                }
            }

            Text(
                text = stringResource(R.string.servers_sort_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ServerSortBy.entries.forEach { sortOption ->
                    FilterChip(
                        selected = uiState.sortBy == sortOption,
                        onClick = { onSortByChange(sortOption) },
                        label = { Text(stringResource(serverSortLabelRes(sortOption))) },
                        modifier = Modifier.testTag("servers_sort_${sortOption.name.lowercase()}")
                    )
                }
            }

            Text(
                text = stringResource(R.string.servers_filter_protocol),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = uiState.protocolFilter == null,
                    onClick = { onProtocolFilterChange(null) },
                    label = { Text(stringResource(R.string.servers_filter_all_protocols)) },
                    modifier = Modifier.testTag("servers_protocol_chip_all")
                )
                ProxyProtocol.entries.forEach { protocol ->
                    FilterChip(
                        selected = uiState.protocolFilter == protocol,
                        onClick = { onProtocolFilterChange(protocol) },
                        label = { Text(protocol.badgeLabel) },
                        modifier = Modifier.testTag("servers_protocol_chip_${protocol.name.lowercase()}")
                    )
                }
            }

            Text(
                text = stringResource(R.string.servers_filter_max_ping),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = uiState.maxPingMs == null,
                    onClick = { onMaxPingChange(null) },
                    label = { Text(stringResource(R.string.servers_filter_max_ping_any)) }
                )
                listOf(250, 500, 1000, 2000).forEach { cap ->
                    val str = NumberFormatter.formatInteger(cap.toLong(), language, numeralsMode)
                    FilterChip(
                        selected = uiState.maxPingMs == cap,
                        onClick = { onMaxPingChange(cap) },
                        label = { Text(stringResource(R.string.servers_filter_max_ping_value, str)) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.servers_filter_country),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedButton(
                    onClick = onResolveMissingCountries,
                    enabled = !uiState.isResolvingCountries
                ) {
                    Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.countries_resolve_action))
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = uiState.countryFilter == null,
                    onClick = { onCountryFilterChange(null) },
                    label = { Text(stringResource(R.string.servers_filter_all_countries)) }
                )
                FilterChip(
                    selected = uiState.countryFilter == "UN",
                    onClick = { onCountryFilterChange("UN") },
                    label = { Text(stringResource(R.string.common_unknown)) }
                )
                uiState.availableCountryCodes.forEach { code ->
                    val flag = CountryFlagDetector.flagForCountryCode(code).orEmpty()
                    val name = CountryFlagDetector.displayCountryName(code, appLocale) ?: code
                    FilterChip(
                        selected = uiState.countryFilter == code,
                        onClick = { onCountryFilterChange(code) },
                        label = { Text("$flag $name".trim()) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("servers_filter_done_btn")
            ) {
                Text(stringResource(R.string.servers_filter_done))
            }
        }
    }
}

internal fun healthFilterLabelRes(filter: ServerHealthFilter): Int = when (filter) {
    ServerHealthFilter.ALL -> R.string.servers_filter_all
    ServerHealthFilter.WORKING -> R.string.servers_filter_working
    ServerHealthFilter.FAILED -> R.string.servers_filter_failed
    ServerHealthFilter.UNTESTED -> R.string.servers_filter_untested
    ServerHealthFilter.COMPATIBLE_ONLY -> R.string.servers_filter_compatible
    ServerHealthFilter.FAVORITES -> R.string.servers_filter_favorites
    ServerHealthFilter.ENABLED_ONLY -> R.string.servers_filter_enabled
}

internal fun serverSortLabelRes(sortBy: ServerSortBy): Int = when (sortBy) {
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

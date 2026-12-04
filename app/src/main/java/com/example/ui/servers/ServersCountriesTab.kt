package com.example.ui.servers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.model.ProxyConfig
import com.example.domain.parser.CountryFlagDetector
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.LatencyBadge
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.VerificationStatusBadge
import java.util.Locale

@Composable
fun ServersCountriesTab(
    countryGroups: List<CountryServerGroup>,
    isResolvingCountries: Boolean,
    appLocale: Locale,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onResolveMissingCountries: () -> Unit,
    onFilterByCountryInAll: (String) -> Unit,
    onActivateServer: (ProxyConfig) -> Unit,
    onOpenServerDetail: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var expandedCountryCode by remember { mutableStateOf<String?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(
                    R.string.countries_summary_count,
                    NumberFormatter.formatInteger(countryGroups.size.toLong(), language, numeralsMode)
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onResolveMissingCountries,
                enabled = !isResolvingCountries,
                modifier = Modifier.testTag("countries_resolve_button")
            ) {
                if (isResolvingCountries) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.countries_resolve_action))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (countryGroups.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Rounded.Public,
                title = stringResource(R.string.servers_empty_title),
                subtitle = stringResource(R.string.servers_empty_subtitle)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("countries_list"),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = countryGroups,
                    key = { it.code }
                ) { group ->
                    val isExpanded = expandedCountryCode == group.code
                    val displayName = if (group.code == "UN") {
                        stringResource(R.string.common_unknown)
                    } else {
                        CountryFlagDetector.displayCountryName(group.code, appLocale) ?: group.code
                    }
                    val totalStr = NumberFormatter.formatInteger(group.totalCount.toLong(), language, numeralsMode)
                    val workingStr = NumberFormatter.formatInteger(group.workingCount.toLong(), language, numeralsMode)

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("country_group_${group.code}"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedCountryCode = if (isExpanded) null else group.code
                                    },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = group.flag ?: "🌐",
                                        style = MaterialTheme.typography.headlineSmall
                                    )
                                    Column {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(R.string.countries_group_stats, workingStr, totalStr),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    group.bestLatencyMs?.let { LatencyBadge(latencyMs = it) }
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null
                                    )
                                }
                            }

                            if (isExpanded) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                TextButton(
                                    onClick = { onFilterByCountryInAll(group.code) },
                                    modifier = Modifier.testTag("country_filter_all_${group.code}")
                                ) {
                                    Icon(Icons.Rounded.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.countries_view_in_all))
                                }
                                group.configs.take(15).forEach { cfg ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onOpenServerDetail(cfg.id) }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    text = cfg.remark.ifBlank { "${cfg.server}:${cfg.port}" },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    ProtocolBadge(protocol = cfg.protocol)
                                                    VerificationStatusBadge(status = cfg.verificationStatus)
                                                    cfg.lastLatencyMs?.let { LatencyBadge(latencyMs = it) }
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            FilledTonalButton(onClick = { onActivateServer(cfg) }) {
                                                Text(stringResource(R.string.servers_connect_action))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

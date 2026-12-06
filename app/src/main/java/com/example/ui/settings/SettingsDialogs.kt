package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.example.core.proxy.SplitTunnelMode
import com.example.domain.model.ProxyProtocol
import com.example.ui.theme.LocalPulseColors
import kotlin.math.roundToInt

@Composable
internal fun SettingsSectionCard(
    icon: ImageVector,
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        }
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
internal fun SettingsActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
internal fun SliderRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChangeFinished: (Float) -> Unit,
    testTag: String? = null
) {
    var localValue by remember(value) { mutableStateOf(value) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        Slider(
            value = localValue,
            onValueChange = { localValue = it },
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = { onValueChangeFinished(localValue) },
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
internal fun <T> SingleChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (item, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(item) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = item == selected,
                            onClick = { onSelect(item) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

@Composable
internal fun DnsSettingsDialog(
    initialPrimary: String,
    initialFallback: String,
    initialIpv6: Boolean,
    initialLeakPrevention: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean, Boolean) -> Unit
) {
    var primary by remember { mutableStateOf(initialPrimary) }
    var fallback by remember { mutableStateOf(initialFallback) }
    var ipv6 by remember { mutableStateOf(initialIpv6) }
    var leak by remember { mutableStateOf(initialLeakPrevention) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_dns_config)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = primary,
                    onValueChange = { primary = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_primary_dns)) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = fallback,
                    onValueChange = { fallback = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_fallback_dns)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = stringResource(R.string.settings_dns_leak_prevention),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.settings_dns_leak_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = leak, onCheckedChange = { leak = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = stringResource(R.string.settings_ipv6),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.settings_ipv6_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = ipv6, onCheckedChange = { ipv6 = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(primary, fallback, ipv6, leak) }) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun SplitTunnelDialog(
    initialMode: SplitTunnelMode,
    initialPackages: Set<String>,
    installedApps: List<InstalledAppEntry>,
    isLoadingApps: Boolean,
    isVpnActive: Boolean,
    language: AppLanguage,
    numerals: NumeralsMode,
    onDismiss: () -> Unit,
    onSave: (SplitTunnelMode, Set<String>) -> Unit
) {
    val pulse = LocalPulseColors.current
    var mode by remember { mutableStateOf(initialMode) }
    var selectedPackages by remember { mutableStateOf(initialPackages) }
    var appFilter by remember { mutableStateOf("") }
    var customPkg by remember { mutableStateOf("") }

    val partition = remember(installedApps, selectedPackages) {
        SettingsViewModel.partitionSplitTunnelPackages(installedApps, selectedPackages)
    }

    val filteredApps = remember(partition.visibleInstalledApps, appFilter, selectedPackages) {
        val q = appFilter.trim().lowercase()
        val matched = if (q.isEmpty()) {
            partition.visibleInstalledApps
        } else {
            partition.visibleInstalledApps.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        matched.sortedWith(
            compareByDescending<InstalledAppEntry> { it.packageName in selectedPackages }
                .thenBy { it.label.lowercase() }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_split_tunneling)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplitTunnelMode.entries.forEach { m ->
                    val res = when (m) {
                        SplitTunnelMode.DISABLED -> R.string.settings_split_disabled
                        SplitTunnelMode.INCLUDE_ONLY -> R.string.settings_split_include
                        SplitTunnelMode.EXCLUDE_SELECTED -> R.string.settings_split_exclude
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { mode = m }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = mode == m, onClick = { mode = m })
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(res), style = MaterialTheme.typography.bodyMedium)
                    }
                }

                if (isVpnActive) {
                    Surface(
                        color = pulse.warningContainer,
                        contentColor = pulse.onWarningContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.settings_split_reconnect_dialog_note),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                if (mode != SplitTunnelMode.DISABLED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = customPkg,
                            onValueChange = { customPkg = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.settings_split_add_pkg_hint)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("split_custom_pkg_input")
                        )
                        IconButton(
                            onClick = {
                                val pkg = customPkg.trim()
                                if (pkg.isNotEmpty()) {
                                    selectedPackages = selectedPackages + pkg
                                    customPkg = ""
                                }
                            },
                            modifier = Modifier.testTag("split_add_custom_pkg_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.common_add)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = appFilter,
                            onValueChange = { appFilter = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.settings_split_search_apps)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("split_search_apps_input")
                        )
                        if (selectedPackages.isNotEmpty()) {
                            TextButton(
                                onClick = { selectedPackages = emptySet() },
                                modifier = Modifier.testTag("split_clear_all_button")
                            ) {
                                Text(stringResource(R.string.settings_split_clear_all))
                            }
                        }
                    }

                    if (isLoadingApps && filteredApps.isEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_split_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .testTag("split_apps_list")
                    ) {
                        if (partition.unavailableSelectedPackages.isNotEmpty()) {
                            item(key = "header_missing") {
                                val formattedCount = NumberFormatter.formatInteger(
                                    partition.unavailableSelectedPackages.size.toLong(),
                                    language,
                                    numerals
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_split_missing_section,
                                            formattedCount
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = pulse.warning,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_split_missing_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            items(
                                items = partition.unavailableSelectedPackages,
                                key = { "missing_$it" }
                            ) { missingPkg ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .testTag("split_missing_pkg_$missingPkg"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = pulse.warning,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        LtrText(
                                            text = missingPkg,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(R.string.settings_split_missing_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = pulse.warning
                                        )
                                    }
                                    IconButton(
                                        onClick = { selectedPackages = selectedPackages - missingPkg }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.settings_split_remove_pkg_cd),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            item(key = "divider_missing") {
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 6.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                            }
                        }

                        items(filteredApps, key = { it.packageName }) { app ->
                            val checked = app.packageName in selectedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPackages = if (checked) {
                                            selectedPackages - app.packageName
                                        } else {
                                            selectedPackages + app.packageName
                                        }
                                    }
                                    .padding(vertical = 4.dp)
                                    .testTag("split_app_row_${app.packageName}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedPackages = if (it) {
                                            selectedPackages + app.packageName
                                        } else {
                                            selectedPackages - app.packageName
                                        }
                                    }
                                )
                                if (app.iconBitmap != null) {
                                    Image(
                                        bitmap = app.iconBitmap,
                                        contentDescription = app.label,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Android,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    LtrText(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(mode, selectedPackages) }) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoConnectFiltersDialog(
    initialProtocol: ProxyProtocol?,
    initialPreferredCountries: Set<String>,
    initialExcludedCountries: Set<String>,
    onDismiss: () -> Unit,
    onSave: (ProxyProtocol?, Set<String>, Set<String>) -> Unit
) {
    var selectedProto by remember { mutableStateOf(initialProtocol) }
    var preferredText by remember { mutableStateOf(initialPreferredCountries.sorted().joinToString(", ")) }
    var excludedText by remember { mutableStateOf(initialExcludedCountries.sorted().joinToString(", ")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_autoconnect_filters_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_autoconnect_preferred_protocol),
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedProto == null,
                        onClick = { selectedProto = null },
                        label = { Text(stringResource(R.string.servers_filter_all_protocols)) }
                    )
                    ProxyProtocol.entries.filter { it != ProxyProtocol.SHADOWSOCKSR }.forEach { proto ->
                        FilterChip(
                            selected = selectedProto == proto,
                            onClick = { selectedProto = proto },
                            label = { Text(proto.badgeLabel) }
                        )
                    }
                }
                OutlinedTextField(
                    value = preferredText,
                    onValueChange = { preferredText = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_autoconnect_preferred_countries)) },
                    placeholder = { Text("DE, NL, US") },
                    modifier = Modifier.fillMaxWidth().testTag("settings_preferred_countries_input")
                )
                OutlinedTextField(
                    value = excludedText,
                    onValueChange = { excludedText = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_autoconnect_excluded_countries)) },
                    placeholder = { Text("CN, IR") },
                    modifier = Modifier.fillMaxWidth().testTag("settings_excluded_countries_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val prefSet = preferredText.split(',', ' ').map { it.trim().uppercase() }
                        .filter { it.length == 2 }.toSet()
                    val exclSet = excludedText.split(',', ' ').map { it.trim().uppercase() }
                        .filter { it.length == 2 }.toSet()
                    onSave(selectedProto, prefSet, exclSet)
                },
                modifier = Modifier.testTag("settings_autoconnect_filters_save")
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun ScoringWeightsDialog(
    initialLatency: Int,
    initialDownload: Int,
    initialPacketLoss: Int,
    initialStability: Int,
    initialUpload: Int,
    language: AppLanguage,
    numerals: NumeralsMode,
    onDismiss: () -> Unit,
    onSave: (Int, Int, Int, Int, Int) -> Unit
) {
    var latency by remember { mutableStateOf(initialLatency) }
    var download by remember { mutableStateOf(initialDownload) }
    var packetLoss by remember { mutableStateOf(initialPacketLoss) }
    var stability by remember { mutableStateOf(initialStability) }
    var upload by remember { mutableStateOf(initialUpload) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_autoconnect_weights_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                SliderRow(
                    title = stringResource(
                        R.string.settings_weight_latency,
                        NumberFormatter.formatInteger(latency.toLong(), language, numerals)
                    ),
                    value = latency.toFloat(),
                    valueRange = 0f..50f,
                    steps = 9,
                    onValueChangeFinished = { latency = it.roundToInt() }
                )
                SliderRow(
                    title = stringResource(
                        R.string.settings_weight_download,
                        NumberFormatter.formatInteger(download.toLong(), language, numerals)
                    ),
                    value = download.toFloat(),
                    valueRange = 0f..50f,
                    steps = 9,
                    onValueChangeFinished = { download = it.roundToInt() }
                )
                SliderRow(
                    title = stringResource(
                        R.string.settings_weight_packet_loss,
                        NumberFormatter.formatInteger(packetLoss.toLong(), language, numerals)
                    ),
                    value = packetLoss.toFloat(),
                    valueRange = 0f..50f,
                    steps = 9,
                    onValueChangeFinished = { packetLoss = it.roundToInt() }
                )
                SliderRow(
                    title = stringResource(
                        R.string.settings_weight_stability,
                        NumberFormatter.formatInteger(stability.toLong(), language, numerals)
                    ),
                    value = stability.toFloat(),
                    valueRange = 0f..50f,
                    steps = 9,
                    onValueChangeFinished = { stability = it.roundToInt() }
                )
                SliderRow(
                    title = stringResource(
                        R.string.settings_weight_upload,
                        NumberFormatter.formatInteger(upload.toLong(), language, numerals)
                    ),
                    value = upload.toFloat(),
                    valueRange = 0f..50f,
                    steps = 9,
                    onValueChangeFinished = { upload = it.roundToInt() }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(latency, download, packetLoss, stability, upload) },
                modifier = Modifier.testTag("settings_weights_save")
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun DiagnosticsReportDialog(
    report: String,
    onShare: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("settings_diagnostics_dialog"),
        title = { Text(stringResource(R.string.settings_diagnostics_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LtrText(
                    text = report.ifBlank { stringResource(R.string.common_unknown) },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.testTag("settings_diagnostics_dialog_clear")
                ) {
                    Text(stringResource(R.string.common_clear))
                }
                TextButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("settings_diagnostics_dialog_share")
                ) {
                    Text(stringResource(R.string.settings_diagnostics_export))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

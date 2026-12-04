package com.example.ui.servers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
import com.example.domain.collector.ManualImportOutcome
import com.example.domain.model.SourceType
import com.example.domain.model.TelegramProxy
import com.example.ui.components.LatencyBadge
import com.example.ui.components.formatCollectionError
import com.example.ui.theme.LocalPulseColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServersAddConfigTab(
    telegramProxies: List<TelegramProxy>,
    lastManualImportOutcome: ManualImportOutcome?,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onOpenAddRepository: () -> Unit,
    onOpenAddSubscription: () -> Unit,
    onOpenSingleConfig: () -> Unit,
    onOpenManualImport: () -> Unit,
    onImportText: (String) -> Unit,
    onEmptyClipboard: () -> Unit,
    onLaunchQrScanner: () -> Unit,
    onPickQrImage: () -> Unit,
    onPickFile: () -> Unit,
    onCheckTelegramProxy: (Long) -> Unit,
    onCopyTelegramProxy: (TelegramProxy) -> Unit,
    onOpenTelegramProxy: (TelegramProxy) -> Unit,
    onDeleteTelegramProxy: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val pulse = LocalPulseColors.current

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("add_config_tab_list"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "import_actions_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.servers_subtab_add_config),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.servers_add_config_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val actionPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                    // Row 1: Add Repository + Add Subscription URL
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onOpenAddRepository,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("add_config_repository_btn")
                        ) {
                            Icon(Icons.Rounded.RssFeed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_add_repository),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = onOpenAddSubscription,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("add_config_subscription_btn")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_add_subscription),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Row 2: Add Single Configuration + Paste Multiple Configurations
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenSingleConfig,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("add_config_single_btn")
                        ) {
                            Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_add_single),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onOpenManualImport,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("sources_import_manual_button")
                        ) {
                            Icon(Icons.Rounded.LibraryAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_paste_multiple),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Row 3: Import from Clipboard + Import from File
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipText = clipboard.getText()?.text
                                if (clipText.isNullOrBlank()) {
                                    onEmptyClipboard()
                                } else {
                                    onImportText(clipText)
                                }
                            },
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("add_config_clipboard_btn")
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_import_clipboard),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onPickFile,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("add_config_file")
                        ) {
                            Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_import_file),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Row 4: Scan QR + Import QR Image
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onLaunchQrScanner,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("sources_qr_camera_quick")
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_scan_qr),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onPickQrImage,
                            contentPadding = actionPadding,
                            modifier = Modifier.weight(1f).testTag("sources_qr_image_quick")
                        ) {
                            Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.add_config_import_qr_image),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Text(
                        text = stringResource(R.string.add_config_supported_formats),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (lastManualImportOutcome != null) {
            item(key = "last_import_validation") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("add_config_validation_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.add_config_validation_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        if (lastManualImportOutcome.error != null) {
                            Text(
                                text = formatCollectionError(context, lastManualImportOutcome.error),
                                style = MaterialTheme.typography.bodySmall,
                                color = pulse.danger
                            )
                        } else {
                            val addedStr = NumberFormatter.formatInteger(lastManualImportOutcome.newlyAddedCount.toLong(), language, numeralsMode)
                            val dupStr = NumberFormatter.formatInteger(lastManualImportOutcome.duplicateCount.toLong(), language, numeralsMode)
                            val failStr = NumberFormatter.formatInteger(lastManualImportOutcome.failedCount.toLong(), language, numeralsMode)
                            Text(
                                text = stringResource(R.string.sources_fb_manual_done, addedStr, dupStr, failStr),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        if (telegramProxies.isNotEmpty()) {
            item(key = "header_mtproto") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(
                            R.string.telegram_proxies_header,
                            NumberFormatter.formatInteger(telegramProxies.size.toLong(), language, numeralsMode)
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.telegram_proxies_isolated_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(items = telegramProxies, key = { "tg_${it.id}" }) { tgProxy ->
                TelegramProxyCard(
                    proxy = tgProxy,
                    onCheck = { onCheckTelegramProxy(tgProxy.id) },
                    onCopy = { onCopyTelegramProxy(tgProxy) },
                    onOpenInTelegram = { onOpenTelegramProxy(tgProxy) },
                    onDelete = { onDeleteTelegramProxy(tgProxy.id) }
                )
            }
        }
    }
}

@Composable
private fun TelegramProxyCard(
    proxy: TelegramProxy,
    onCheck: () -> Unit,
    onCopy: () -> Unit,
    onOpenInTelegram: () -> Unit,
    onDelete: () -> Unit
) {
    val pulse = LocalPulseColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tg_proxy_card_${proxy.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    LtrText(
                        text = "${proxy.server}:${proxy.port}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = proxy.sourceName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                when (proxy.isReachable) {
                    true -> {
                        proxy.lastLatencyMs?.let { LatencyBadge(latencyMs = it) }
                    }
                    false -> {
                        Surface(color = pulse.dangerContainer, contentColor = pulse.onDangerContainer, shape = RoundedCornerShape(6.dp)) {
                            Text(
                                text = stringResource(R.string.testing_status_failed),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    null -> Unit
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onCheck) {
                    Icon(Icons.Rounded.NetworkCheck, contentDescription = stringResource(R.string.telegram_proxy_check))
                }
                IconButton(onClick = onCopy) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.telegram_proxy_copy))
                }
                IconButton(onClick = onOpenInTelegram) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = stringResource(R.string.telegram_proxy_open))
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.common_delete))
                }
            }
        }
    }
}

package com.example.ui.servers

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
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
import com.example.data.collector.ManualImportPreview
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.SourceType
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.formatCollectionError
import com.example.ui.theme.LocalPulseColors

@Composable
fun RenameServerDialog(
    initialRemark: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(initialRemark) { mutableStateOf(initialRemark) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.servers_edit_remark)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text(stringResource(R.string.servers_remark_label)) },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text) },
                enabled = text.isNotBlank()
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
fun DeleteServerConfirmDialog(
    target: ProxyConfig,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.servers_delete_confirm_title)) },
        text = {
            Text(
                stringResource(
                    R.string.servers_delete_confirm_body,
                    target.remark.ifBlank { "${target.server}:${target.port}" }
                )
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(stringResource(R.string.common_delete))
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
fun AddSourceDialog(
    onDismiss: () -> Unit,
    onAddTelegram: (String, String?, Int, Int) -> Unit,
    onAddUrl: (String, SourceType, String?) -> Unit,
    initialType: SourceType = SourceType.TELEGRAM_CHANNEL
) {
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    var location by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var maxPages by remember { mutableStateOf("3") }
    var recentLimit by remember { mutableStateOf("60") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sources_add_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        SourceType.TELEGRAM_CHANNEL to R.string.source_type_telegram,
                        SourceType.SUBSCRIPTION_URL to R.string.source_type_subscription,
                        SourceType.RAW_URL to R.string.source_type_raw,
                        SourceType.CUSTOM_BACKEND to R.string.source_type_backend
                    ).forEach { (type, labelRes) ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(stringResource(labelRes)) }
                        )
                    }
                }

                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    singleLine = true,
                    label = {
                        Text(
                            if (selectedType == SourceType.TELEGRAM_CHANNEL) {
                                stringResource(R.string.sources_channel_label)
                            } else {
                                stringResource(R.string.sources_url_label)
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            if (selectedType == SourceType.TELEGRAM_CHANNEL) {
                                stringResource(R.string.sources_channel_hint)
                            } else {
                                stringResource(R.string.sources_url_hint)
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sources_dialog_location_input")
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.sources_name_optional_label)) },
                    modifier = Modifier.fillMaxWidth()
                )

                if (selectedType == SourceType.TELEGRAM_CHANNEL) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = maxPages,
                            onValueChange = { maxPages = it.filter(Char::isDigit) },
                            singleLine = true,
                            label = { Text(stringResource(R.string.sources_max_pages_label)) },
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = recentLimit,
                            onValueChange = { recentLimit = it.filter(Char::isDigit) },
                            singleLine = true,
                            label = { Text(stringResource(R.string.sources_recent_limit_label)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val optLabel = label.trim().ifEmpty { null }
                    if (selectedType == SourceType.TELEGRAM_CHANNEL) {
                        val pages = (maxPages.toIntOrNull() ?: 3).coerceIn(1, 20)
                        val limit = (recentLimit.toIntOrNull() ?: 60).coerceIn(1, 1000)
                        onAddTelegram(location, optLabel, pages, limit)
                    } else {
                        onAddUrl(location, selectedType, optLabel)
                    }
                },
                enabled = location.isNotBlank(),
                modifier = Modifier.testTag("sources_dialog_confirm")
            ) {
                Text(stringResource(R.string.common_add))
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
fun EditTelegramSourceDialog(
    source: ConfigSource,
    onDismiss: () -> Unit,
    onSave: (String, Int, Int) -> Unit
) {
    var name by remember(source) { mutableStateOf(source.name) }
    var maxPages by remember(source) { mutableStateOf(source.telegramMaxPages.toString()) }
    var recentLimit by remember(source) { mutableStateOf(source.telegramRecentLimit.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sources_edit_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.servers_remark_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = maxPages,
                    onValueChange = { maxPages = it.filter(Char::isDigit) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.sources_max_pages_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = recentLimit,
                    onValueChange = { recentLimit = it.filter(Char::isDigit) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.sources_recent_limit_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val pages = (maxPages.toIntOrNull() ?: 3).coerceIn(1, 20)
                    val limit = (recentLimit.toIntOrNull() ?: 60).coerceIn(1, 1000)
                    onSave(name, pages, limit)
                }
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
fun EditUrlSourceDialog(
    source: ConfigSource,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember(source) { mutableStateOf(source.name) }
    var url by remember(source) { mutableStateOf(source.location) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sources_edit_url_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.servers_remark_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.sources_url_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, url) },
                enabled = url.isNotBlank()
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
fun ManualImportDialog(
    onDismiss: () -> Unit,
    onImportText: (String) -> Unit,
    onPreviewQrPayload: (String) -> Unit,
    onPickFile: () -> Unit,
    onLaunchQrCamera: () -> Unit,
    onPickQrImage: () -> Unit,
    singleConfigMode: Boolean = false
) {
    val clipboard = LocalClipboardManager.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var inputText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (singleConfigMode) R.string.add_config_single_title else R.string.sources_manual_import_title
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(stringResource(R.string.sources_paste_uris_tab), maxLines = 1) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.sources_qr_payload_tab), maxLines = 1) }
                    )
                }

                if (selectedTab == 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onLaunchQrCamera,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sources_scan_qr_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.sources_scan_qr_button),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onPickQrImage,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sources_import_qr_image_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Image,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.sources_import_qr_image_button),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    singleLine = singleConfigMode && selectedTab == 0,
                    minLines = if (singleConfigMode && selectedTab == 0) 1 else 4,
                    maxLines = if (singleConfigMode && selectedTab == 0) 2 else 7,
                    placeholder = {
                        Text(
                            when {
                                selectedTab == 1 -> stringResource(R.string.sources_qr_payload_hint)
                                singleConfigMode -> stringResource(R.string.add_config_single_hint)
                                else -> stringResource(R.string.sources_paste_uris_hint)
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sources_manual_import_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val clip = clipboard.getText()?.text
                            if (!clip.isNullOrBlank()) {
                                inputText = clip
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sources_paste_from_clipboard),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (selectedTab == 0) {
                        OutlinedButton(
                            onClick = onPickFile,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FileOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.sources_import_file_btn),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (selectedTab == 0) {
                        onImportText(inputText)
                    } else {
                        onPreviewQrPayload(inputText)
                    }
                },
                enabled = inputText.isNotBlank(),
                modifier = Modifier.testTag("sources_manual_import_confirm")
            ) {
                Text(stringResource(R.string.sources_import_action))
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
fun QrPreviewDialog(
    preview: ManualImportPreview,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val pulse = LocalPulseColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("qr_preview_dialog"),
        title = {
            Text(
                if (preview.detectedSubscriptionUrl != null) {
                    stringResource(R.string.qr_preview_subscription_title)
                } else {
                    stringResource(R.string.qr_preview_title)
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    preview.error != null -> {
                        Text(
                            text = formatCollectionError(context, preview.error),
                            color = pulse.danger,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    preview.containsRedactedPlaceholder -> {
                        Surface(
                            color = pulse.warningContainer,
                            contentColor = pulse.onWarningContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.qr_preview_redacted_warning),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    preview.detectedSubscriptionUrl != null -> {
                        LtrText(
                            text = preview.detectedSubscriptionUrl,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    else -> {
                        val validCount = NumberFormatter.formatInteger(preview.newConfigs.size.toLong(), language, numeralsMode)
                        val dupCount = NumberFormatter.formatInteger(
                            (preview.alreadyInLibraryCount + preview.batchDuplicateCount).toLong(),
                            language,
                            numeralsMode
                        )
                        val failCount = NumberFormatter.formatInteger(preview.failedCount.toLong(), language, numeralsMode)

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(color = pulse.healthyContainer, contentColor = pulse.onHealthyContainer, shape = RoundedCornerShape(8.dp)) {
                                Text(
                                    text = stringResource(R.string.qr_preview_valid_count, validCount),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            if (preview.alreadyInLibraryCount + preview.batchDuplicateCount > 0) {
                                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        text = stringResource(R.string.qr_preview_duplicate_count, dupCount),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            if (preview.failedCount > 0) {
                                Surface(color = pulse.dangerContainer, contentColor = pulse.onDangerContainer, shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        text = stringResource(R.string.qr_preview_failed_count, failCount),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (preview.newConfigs.isEmpty() && preview.alreadyInLibraryCount == 0) {
                            Text(
                                text = stringResource(R.string.qr_preview_no_valid_configs),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            preview.newConfigs.take(5).forEach { cfg ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ProtocolBadge(protocol = cfg.protocol)
                                            Text(
                                                text = cfg.remark.ifBlank { "${cfg.server}:${cfg.port}" },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        LtrText(
                                            text = "${cfg.server}:${cfg.port}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (preview.canCommit) {
                val label = if (preview.detectedSubscriptionUrl != null) {
                    stringResource(R.string.qr_preview_subscription_confirm)
                } else {
                    stringResource(
                        R.string.qr_preview_confirm_import,
                        NumberFormatter.formatInteger(preview.newConfigs.size.toLong(), language, numeralsMode)
                    )
                }
                TextButton(
                    onClick = onConfirm,
                    modifier = Modifier.testTag("qr_preview_confirm_button")
                ) {
                    Text(label)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

package com.example.ui.qr

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.LtrText
import com.example.core.qr.QrCodeCodec
import com.example.domain.model.ProxyConfig
import com.example.domain.qr.ProxyExportSanitizer
import com.example.ui.theme.LocalPulseColors
import kotlinx.coroutines.launch

@Composable
fun QrExportDialog(
    config: ProxyConfig,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val pulse = LocalPulseColors.current

    val summary = remember(config) { ProxyExportSanitizer.prepareExportReview(config) }
    var includeCredentials by remember { mutableStateOf(false) }

    val payloadToExport = if (includeCredentials) summary.fullUri else summary.redactedUri
    val qrBitmap = remember(payloadToExport) {
        QrCodeCodec.encodeQrBitmap(payloadToExport, sizePx = 640).getOrNull()
    }
    val qrImageBitmap = remember(qrBitmap) { qrBitmap?.asImageBitmap() }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png")
    ) { destUri ->
        if (destUri != null && qrBitmap != null) {
            scope.launch {
                val res = QrCodeCodec.writeQrPngToUri(context, qrBitmap, destUri)
                onMessage(
                    if (res.isSuccess) {
                        context.getString(R.string.qr_export_saved_success)
                    } else {
                        context.getString(R.string.qr_export_failed)
                    }
                )
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("qr_export_dialog"),
        title = { Text(stringResource(R.string.qr_export_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // QR Preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrImageBitmap != null) {
                        Image(
                            bitmap = qrImageBitmap,
                            contentDescription = summary.displayTitle,
                            modifier = Modifier
                                .size(210.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .padding(8.dp)
                                .testTag("qr_export_bitmap")
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.qr_export_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = pulse.danger
                        )
                    }
                }

                // Credential safety toggle (Redacted by default)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { includeCredentials = !includeCredentials },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.qr_export_include_credentials),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Switch(
                        checked = includeCredentials,
                        onCheckedChange = { includeCredentials = it },
                        modifier = Modifier.testTag("qr_export_credentials_switch")
                    )
                }

                Surface(
                    color = if (includeCredentials) pulse.warningContainer else pulse.healthyContainer,
                    contentColor = if (includeCredentials) pulse.onWarningContainer else pulse.onHealthyContainer,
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
                            text = if (includeCredentials) {
                                stringResource(R.string.qr_export_credential_warning)
                            } else {
                                stringResource(R.string.qr_export_redacted_notice)
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                // Field-by-field export review
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ReviewFieldRow(
                            label = stringResource(R.string.qr_export_review_protocol),
                            value = summary.protocolLabel,
                            ltr = true
                        )
                        ReviewFieldRow(
                            label = stringResource(R.string.qr_export_review_endpoint),
                            value = summary.endpoint,
                            ltr = true
                        )
                        ReviewFieldRow(
                            label = stringResource(R.string.qr_export_review_transport),
                            value = summary.transportSummary,
                            ltr = true
                        )
                        ReviewFieldRow(
                            label = stringResource(R.string.qr_export_review_credentials),
                            value = if (includeCredentials) {
                                stringResource(R.string.qr_export_included_badge)
                            } else {
                                stringResource(R.string.qr_export_redacted_badge)
                            },
                            ltr = false
                        )
                    }
                }

                // Action buttons: Share PNG, Save PNG, Copy URI
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val bmp = qrBitmap ?: return@OutlinedButton
                            scope.launch {
                                val uriRes = QrCodeCodec.writeQrPngToCacheForShare(
                                    context = context,
                                    bitmap = bmp,
                                    fileName = "proxypulse_${summary.protocolLabel}_${config.server}.png"
                                )
                                uriRes.onSuccess { uri ->
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, summary.displayTitle)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    runCatching {
                                        context.startActivity(
                                            Intent.createChooser(
                                                shareIntent,
                                                context.getString(R.string.qr_export_share_qr)
                                            )
                                        )
                                    }.onFailure {
                                        onMessage(context.getString(R.string.qr_export_failed))
                                    }
                                }.onFailure {
                                    onMessage(context.getString(R.string.qr_export_failed))
                                }
                            }
                        },
                        enabled = qrBitmap != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("qr_export_share_button")
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.qr_export_share_qr),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val safePrefix = config.server.replace(Regex("[^A-Za-z0-9._-]"), "_")
                                .ifBlank { "server" }
                            createDocumentLauncher.launch("proxypulse_${safePrefix}.png")
                        },
                        enabled = qrBitmap != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("qr_export_save_button")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.qr_export_save_qr),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(payloadToExport))
                        onMessage(context.getString(R.string.server_detail_copied))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("qr_export_copy_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.qr_export_copy_payload))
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
private fun ReviewFieldRow(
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
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp)
        )
        if (ltr) {
            LtrText(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

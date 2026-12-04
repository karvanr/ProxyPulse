package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.example.worker.AutoConnectPhase
import com.example.worker.StartupAutomationState
import com.example.worker.StartupSyncPhase
import com.example.worker.StartupTestPhase

@Composable
fun StartupAutomationBanner(
    state: StartupAutomationState,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onRetrySync: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasContent = state.syncPhase != StartupSyncPhase.Idle ||
        state.testPhase != StartupTestPhase.Idle ||
        state.autoConnectPhase != AutoConnectPhase.Idle
    if (!hasContent || state.bannerDismissed) return

    val syncText = when (val s = state.syncPhase) {
        StartupSyncPhase.Idle -> null
        StartupSyncPhase.Preparing -> stringResource(R.string.startup_sync_preparing)
        StartupSyncPhase.CheckingConnection -> stringResource(R.string.startup_sync_checking)
        StartupSyncPhase.WaitingForNetwork -> stringResource(R.string.startup_sync_waiting_network)
        is StartupSyncPhase.SynchronizingSources -> stringResource(
            R.string.startup_sync_progress,
            NumberFormatter.formatInteger(s.completed.toLong(), language, numeralsMode),
            NumberFormatter.formatInteger(s.total.toLong(), language, numeralsMode),
            s.currentSourceName
        )
        is StartupSyncPhase.Completed -> stringResource(
            R.string.startup_sync_completed,
            NumberFormatter.formatInteger(s.newlyAddedConfigs.toLong(), language, numeralsMode),
            NumberFormatter.formatInteger(s.telegramProxiesAdded.toLong(), language, numeralsMode)
        )
        is StartupSyncPhase.PartiallyCompleted -> stringResource(
            R.string.startup_sync_partial,
            NumberFormatter.formatInteger(s.succeededSources.toLong(), language, numeralsMode),
            NumberFormatter.formatInteger((s.succeededSources + s.failedSources).toLong(), language, numeralsMode),
            NumberFormatter.formatInteger(s.newlyAddedConfigs.toLong(), language, numeralsMode)
        )
        is StartupSyncPhase.Failed -> stringResource(R.string.startup_sync_failed, s.message)
    }

    val testText = when (val t = state.testPhase) {
        StartupTestPhase.Idle -> null
        is StartupTestPhase.Queued -> stringResource(
            R.string.startup_test_queued,
            NumberFormatter.formatInteger(t.totalCount.toLong(), language, numeralsMode)
        )
        StartupTestPhase.Running -> stringResource(R.string.startup_test_running)
        is StartupTestPhase.Completed -> stringResource(
            R.string.startup_test_completed,
            NumberFormatter.formatInteger(t.passedCount.toLong(), language, numeralsMode),
            NumberFormatter.formatInteger(t.failedCount.toLong(), language, numeralsMode)
        )
        is StartupTestPhase.Skipped -> null
    }

    val autoText = when (val a = state.autoConnectPhase) {
        AutoConnectPhase.Idle,
        AutoConnectPhase.NeedsConsent,
        is AutoConnectPhase.Skipped -> null
        is AutoConnectPhase.NeedsVpnPermission -> stringResource(R.string.startup_auto_needs_permission)
        AutoConnectPhase.SelectingBest -> stringResource(R.string.startup_auto_selecting)
        is AutoConnectPhase.TryingCandidate -> stringResource(
            R.string.startup_auto_trying,
            a.configRemark,
            NumberFormatter.formatInteger(a.attempt.toLong(), language, numeralsMode),
            NumberFormatter.formatInteger(a.maxAttempts.toLong(), language, numeralsMode)
        )
        is AutoConnectPhase.Connected -> stringResource(
            R.string.startup_auto_connected,
            a.configRemark,
            NumberFormatter.formatInteger(a.score.toLong(), language, numeralsMode)
        )
        is AutoConnectPhase.Failed -> stringResource(R.string.startup_auto_failed)
    }

    if (syncText == null && testText == null && autoText == null) return

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_startup_banner"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (state.autoConnectPhase is AutoConnectPhase.TryingCandidate) {
                            Icons.Rounded.AutoAwesome
                        } else {
                            Icons.Rounded.Sync
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = syncText ?: testText ?: autoText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRetrySync,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("home_startup_retry_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.startup_sync_retry),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (!state.isBusy) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("home_startup_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.common_close),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (state.isBusy) {
                val syncPhase = state.syncPhase
                if (syncPhase is StartupSyncPhase.SynchronizingSources && syncPhase.total > 0) {
                    LinearProgressIndicator(
                        progress = { syncPhase.completed.toFloat() / syncPhase.total.toFloat() },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            val secondaryLine = when {
                syncText != null && testText != null -> testText
                syncText != null && autoText != null -> autoText
                testText != null && autoText != null -> autoText
                else -> null
            }
            if (secondaryLine != null) {
                Text(
                    text = secondaryLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun AutoConnectConsentDialog(
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("auto_connect_consent_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text(stringResource(R.string.auto_connect_consent_title)) },
        text = { Text(stringResource(R.string.auto_connect_consent_body)) },
        confirmButton = {
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag("auto_connect_consent_accept")
            ) {
                Text(stringResource(R.string.auto_connect_consent_allow))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDecline,
                modifier = Modifier.testTag("auto_connect_consent_decline")
            ) {
                Text(stringResource(R.string.auto_connect_consent_decline))
            }
        }
    )
}

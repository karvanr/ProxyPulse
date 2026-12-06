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
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TestStage
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunAbortReason
import com.example.ui.components.LatencyBadge
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.VerificationStatusBadge
import com.example.ui.components.formatDurationHms
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServersTestingTab(
    uiState: ServersUiState,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onStartTestAll: () -> Unit,
    onStartTestSelected: () -> Unit,
    onStartTestUntested: () -> Unit,
    onStartTestVisible: () -> Unit,
    onTestSingle: (ProxyConfig) -> Unit,
    onPauseTests: () -> Unit,
    onResumeTests: () -> Unit,
    onStopTests: () -> Unit,
    onToggleSpeedTest: (Boolean) -> Unit,
    onDeleteDeadConfigs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isTestingActive = uiState.testProgress is TestProgress.CheckingBaseline || uiState.testProgress is TestProgress.Running
    val compatibleConfigs = remember(uiState.allConfigs, uiState.filteredConfigs, uiState.selectedConfigId) {
        val selected = uiState.selectedConfigId?.let { id ->
            uiState.allConfigs.firstOrNull { it.id == id && it.isEnabled && SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        }
        val pool = (uiState.filteredConfigs.ifEmpty { uiState.allConfigs })
            .filter { it.isEnabled && SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        buildList {
            if (selected != null) add(selected)
            pool.forEach { cfg -> if (none { it.id == cfg.id }) add(cfg) }
        }.take(12)
    }

    var liveElapsedMs by remember(uiState.testStartedAtMs, isTestingActive) {
        mutableLongStateOf(
            uiState.testStartedAtMs?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) } ?: 0L
        )
    }
    LaunchedEffect(uiState.testStartedAtMs, isTestingActive) {
        val startMs = uiState.testStartedAtMs
        if (isTestingActive && startMs != null) {
            while (true) {
                liveElapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                delay(1_000L)
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("testing_tab_list"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "testing_controls_card") {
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
                        text = stringResource(R.string.testing_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.servers_testing_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isTestingActive) {
                            Button(
                                onClick = { if (uiState.isTestPaused) onResumeTests() else onPauseTests() },
                                modifier = Modifier.testTag("servers_test_pause_resume")
                            ) {
                                Icon(
                                    imageVector = if (uiState.isTestPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(if (uiState.isTestPaused) R.string.testing_resume else R.string.testing_pause))
                            }
                            OutlinedButton(
                                onClick = onStopTests,
                                modifier = Modifier.testTag("servers_test_stop")
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.testing_stop))
                            }
                        } else {
                            Button(
                                onClick = onStartTestAll,
                                enabled = uiState.allConfigs.any { it.isEnabled },
                                modifier = Modifier.testTag("servers_test_all")
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.servers_test_all))
                            }
                            FilledTonalButton(
                                onClick = onStartTestSelected,
                                enabled = uiState.selectedConfigId != null || uiState.filteredConfigs.isNotEmpty(),
                                modifier = Modifier.testTag("servers_test_selected")
                            ) {
                                Text(stringResource(R.string.servers_test_selected))
                            }
                            FilledTonalButton(
                                onClick = onStartTestUntested,
                                enabled = uiState.untestedCount > 0,
                                modifier = Modifier.testTag("servers_test_untested")
                            ) {
                                Text(stringResource(R.string.servers_test_untested))
                            }
                            OutlinedButton(
                                onClick = onStartTestVisible,
                                enabled = uiState.filteredConfigs.isNotEmpty(),
                                modifier = Modifier.testTag("testing_start_visible_btn")
                            ) {
                                Text(stringResource(R.string.servers_test_visible))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = stringResource(R.string.testing_speed_test_toggle),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Switch(
                            checked = uiState.runStage3SpeedTest,
                            onCheckedChange = onToggleSpeedTest,
                            modifier = Modifier.testTag("servers_toggle_speed_test")
                        )
                    }
                }
            }
        }

        item(key = "live_test_progress_item") {
            LiveTestingProgressStrip(
                progress = uiState.testProgress,
                isPaused = uiState.isTestPaused,
                elapsedMs = liveElapsedMs,
                language = language,
                numeralsMode = numeralsMode
            )
        }

        if (compatibleConfigs.isNotEmpty()) {
            item(key = "testing_individual_card") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("testing_individual_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.testing_individual_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.testing_individual_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        compatibleConfigs.forEach { cfg ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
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
                                OutlinedButton(
                                    onClick = { onTestSingle(cfg) },
                                    enabled = !isTestingActive,
                                    modifier = Modifier.testTag("testing_individual_btn_${cfg.id}")
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.servers_subtab_testing))
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "dead_servers_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.servers_dead_configs_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.servers_dead_configs_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onDeleteDeadConfigs,
                        enabled = uiState.allConfigs.any { it.consecutiveFailures > 0 && !it.isFavorite },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("testing_clear_failed_btn")
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.servers_clear_failed))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveTestingProgressStrip(
    progress: TestProgress,
    isPaused: Boolean,
    elapsedMs: Long = 0L,
    compact: Boolean = false,
    language: AppLanguage,
    numeralsMode: NumeralsMode
) {
    when (progress) {
        TestProgress.Idle -> return
        TestProgress.CheckingBaseline -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("testing_metrics_card")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.testing_stage_baseline), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.testing_metric_duration, formatDurationHms(elapsedMs)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        is TestProgress.Running -> {
            val stageRes = when (progress.stage) {
                TestStage.STAGE1_TCP_TLS -> R.string.testing_stage_1
                TestStage.STAGE2_REAL_HTTP -> R.string.testing_stage_2
                TestStage.STAGE3_SPEED -> R.string.testing_stage_3
            }
            val doneStr = NumberFormatter.formatInteger(progress.completedInStage.toLong(), language, numeralsMode)
            val totalStr = NumberFormatter.formatInteger(progress.totalInStage.toLong(), language, numeralsMode)
            val passedStr = NumberFormatter.formatInteger(progress.passedCount.toLong(), language, numeralsMode)
            val failedStr = NumberFormatter.formatInteger(progress.failedCount.toLong(), language, numeralsMode)
            val remaining = (progress.totalInStage - progress.completedInStage).coerceAtLeast(0)
            val remainingStr = NumberFormatter.formatInteger(remaining.toLong(), language, numeralsMode)
            val durationStr = formatDurationHms(elapsedMs)

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("testing_metrics_card")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = buildString {
                            append(stringResource(stageRes))
                            append(" ($doneStr/$totalStr)")
                            if (isPaused) append(" • ${stringResource(R.string.testing_paused_tag)}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = {
                            if (progress.totalInStage > 0) progress.completedInStage.toFloat() / progress.totalInStage.toFloat() else 0f
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (progress.currentRemark.isNotBlank() && !compact) {
                        Text(
                            text = stringResource(R.string.testing_metric_current, progress.currentRemark),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!compact) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(stringResource(R.string.testing_metric_completed, doneStr), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.testing_metric_working, passedStr), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.testing_metric_failed, failedStr), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.testing_metric_remaining, remainingStr), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.testing_metric_duration, durationStr), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        is TestProgress.Aborted -> {
            val msgRes = when (progress.reason) {
                TestRunAbortReason.NO_NETWORK -> R.string.testing_abort_no_network
                TestRunAbortReason.CORE_UNAVAILABLE -> R.string.testing_abort_no_core
                TestRunAbortReason.NO_CONFIGS_TO_TEST -> R.string.testing_abort_no_configs
                TestRunAbortReason.OUTAGE_GUARD -> R.string.testing_abort_outage_guard
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("testing_metrics_card")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(msgRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(
                            R.string.testing_metric_duration,
                            formatDurationHms(progress.summary.durationMs)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        is TestProgress.Completed -> {
            val s = progress.summary
            val completedStr = NumberFormatter.formatInteger(s.totalCandidates.toLong(), language, numeralsMode)
            val workingStr = NumberFormatter.formatInteger(s.stage2PassedCount.toLong(), language, numeralsMode)
            val failedStr = NumberFormatter.formatInteger(s.failedCount.toLong(), language, numeralsMode)
            val remainingStr = NumberFormatter.formatInteger(0L, language, numeralsMode)
            val durationStr = formatDurationHms(s.durationMs)

            val summaryText = stringResource(
                R.string.testing_summary_banner,
                completedStr,
                workingStr,
                NumberFormatter.formatInteger(s.autoRemovedCount.toLong(), language, numeralsMode)
            )
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("testing_metrics_card")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(stringResource(R.string.testing_metric_completed, completedStr), style = MaterialTheme.typography.labelSmall)
                        Text(stringResource(R.string.testing_metric_working, workingStr), style = MaterialTheme.typography.labelSmall)
                        Text(stringResource(R.string.testing_metric_failed, failedStr), style = MaterialTheme.typography.labelSmall)
                        Text(stringResource(R.string.testing_metric_remaining, remainingStr), style = MaterialTheme.typography.labelSmall)
                        Text(stringResource(R.string.testing_metric_duration, durationStr), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        is TestProgress.Failed -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("testing_failed_card")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.testing_run_failed_title),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = progress.errorMessage,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (progress.partialOutcomes.isNotEmpty()) {
                        val preservedStr = NumberFormatter.formatInteger(
                            progress.partialOutcomes.size.toLong(),
                            language,
                            numeralsMode
                        )
                        Text(
                            text = stringResource(R.string.testing_partial_outcomes_preserved, preservedStr),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    progress.summary?.let { s ->
                        Text(
                            text = stringResource(R.string.testing_metric_duration, formatDurationHms(s.durationMs)),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

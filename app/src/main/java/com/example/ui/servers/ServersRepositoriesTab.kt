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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.ContentDirectionText
import com.example.core.i18n.LtrText
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepoId
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.data.repository.SourceRepository
import com.example.domain.collector.CollectionProgress
import com.example.domain.model.ConfigSource
import com.example.domain.model.SourceType
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.formatSourceErrorLogCode
import com.example.ui.theme.LocalPulseColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServersRepositoriesTab(
    sources: List<ConfigSource>,
    configCountsBySourceId: Map<Long, Int>,
    settings: UserSettings,
    collectionProgress: CollectionProgress,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onSetUseAllRepositories: (Boolean) -> Unit,
    onSetRepoSelected: (String, Boolean) -> Unit,
    onSaveGithubMirror: (String) -> Unit,
    onCollectRepository: (BuiltInRepoId) -> Unit,
    onRefreshAll: () -> Unit,
    onCancelRefresh: () -> Unit,
    onOpenAddSource: () -> Unit,
    onRestoreDefaults: () -> Unit,
    onSetSourceEnabled: (Long, Boolean) -> Unit,
    onCollectSingle: (Long) -> Unit,
    onRequestEditSource: (ConfigSource) -> Unit,
    onRequestDeleteSource: (ConfigSource) -> Unit,
    modifier: Modifier = Modifier
) {
    var mirrorInput by remember(settings.githubMirrorBaseUrl) { mutableStateOf(settings.githubMirrorBaseUrl) }

    val tgProtoSources = sources.filter { it.builtInGroup == SourceRepository.GROUP_TGPROTO }
    val barryFarSources = sources.filter { it.builtInGroup == SourceRepository.GROUP_BARRYFAR }
    val igareckSources = sources.filter { it.builtInGroup == SourceRepository.GROUP_IGARECK }
    val customSources = sources.filter {
        !it.isBuiltIn || (
            it.builtInGroup != SourceRepository.GROUP_TGPROTO &&
                it.builtInGroup != SourceRepository.GROUP_BARRYFAR &&
                it.builtInGroup != SourceRepository.GROUP_IGARECK
            )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("sources_list"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "repo_selector_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().testTag("repo_selector_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.repository_selector_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.repository_selector_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.repository_selector_use_all),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = settings.useAllRepositories,
                            onCheckedChange = onSetUseAllRepositories,
                            modifier = Modifier.testTag("repo_use_all_switch")
                        )
                    }
                }
            }
        }

        // Built-in repository overview cards (always visible so users can inspect & control each repo)
        item(key = "repo_card_${BuiltInRepoId.TGPROTO.key}") {
            BuiltInRepositoryCard(
                repoId = BuiltInRepoId.TGPROTO,
                title = stringResource(R.string.sources_group_tgproto),
                description = stringResource(R.string.servers_repo_tgproto_desc),
                feeds = tgProtoSources,
                configCountsBySourceId = configCountsBySourceId,
                settings = settings,
                language = language,
                numeralsMode = numeralsMode,
                onToggleSelected = { enabled ->
                    if (settings.useAllRepositories) {
                        onSetUseAllRepositories(false)
                    }
                    onSetRepoSelected(BuiltInRepoId.TGPROTO.key, enabled)
                },
                onSyncRepository = { onCollectRepository(BuiltInRepoId.TGPROTO) }
            )
        }

        item(key = "repo_card_${BuiltInRepoId.BARRYFAR.key}") {
            BuiltInRepositoryCard(
                repoId = BuiltInRepoId.BARRYFAR,
                title = stringResource(R.string.sources_group_barryfar),
                description = stringResource(R.string.servers_repo_barryfar_desc),
                feeds = barryFarSources,
                configCountsBySourceId = configCountsBySourceId,
                settings = settings,
                language = language,
                numeralsMode = numeralsMode,
                onToggleSelected = { enabled ->
                    if (settings.useAllRepositories) {
                        onSetUseAllRepositories(false)
                    }
                    onSetRepoSelected(BuiltInRepoId.BARRYFAR.key, enabled)
                },
                onSyncRepository = { onCollectRepository(BuiltInRepoId.BARRYFAR) }
            )
        }

        item(key = "repo_card_${BuiltInRepoId.IGARECK.key}") {
            BuiltInRepositoryCard(
                repoId = BuiltInRepoId.IGARECK,
                title = stringResource(R.string.sources_group_igareck),
                description = stringResource(R.string.sources_igareck_desc),
                feeds = igareckSources,
                configCountsBySourceId = configCountsBySourceId,
                settings = settings,
                language = language,
                numeralsMode = numeralsMode,
                onToggleSelected = { enabled ->
                    if (settings.useAllRepositories) {
                        onSetUseAllRepositories(false)
                    }
                    onSetRepoSelected(BuiltInRepoId.IGARECK.key, enabled)
                },
                onSyncRepository = { onCollectRepository(BuiltInRepoId.IGARECK) }
            )
        }

        item(key = "github_mirror_card") {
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
                        text = stringResource(R.string.settings_github_mirror_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = mirrorInput,
                        onValueChange = { mirrorInput = it },
                        label = { Text(stringResource(R.string.settings_github_mirror_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("github_mirror_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = { onSaveGithubMirror(mirrorInput) },
                            modifier = Modifier.testTag("github_mirror_save")
                        ) {
                            Text(stringResource(R.string.common_save))
                        }
                    }
                }
            }
        }

        item(key = "sources_toolbar") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (collectionProgress is CollectionProgress.Running) {
                    Button(
                        onClick = onCancelRefresh,
                        modifier = Modifier.testTag("sources_stop_button")
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.sources_stop_refresh))
                    }
                } else {
                    Button(
                        onClick = onRefreshAll,
                        enabled = sources.any { it.isEnabled },
                        modifier = Modifier.testTag("sources_refresh_all_button")
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.sources_refresh_all))
                    }
                }
                FilledTonalButton(
                    onClick = onOpenAddSource,
                    modifier = Modifier.testTag("sources_add_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.sources_add_source))
                }
                TextButton(
                    onClick = onRestoreDefaults,
                    modifier = Modifier.testTag("sources_restore_defaults_button")
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.sources_restore_defaults))
                }
            }
        }

        if (collectionProgress is CollectionProgress.Running) {
            item(key = "collection_progress_strip") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val doneStr = NumberFormatter.formatInteger(collectionProgress.completedSources.toLong(), language, numeralsMode)
                        val totalStr = NumberFormatter.formatInteger(collectionProgress.totalSources.toLong(), language, numeralsMode)
                        Text(
                            text = stringResource(R.string.sources_progress_status, doneStr, totalStr, collectionProgress.currentSourceName),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        LinearProgressIndicator(
                            progress = {
                                if (collectionProgress.totalSources > 0) {
                                    collectionProgress.completedSources.toFloat() / collectionProgress.totalSources.toFloat()
                                } else 0f
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        item(key = "header_custom") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RepoGroupHeader(title = stringResource(R.string.sources_group_custom))
                Text(
                    text = stringResource(R.string.repo_custom_section_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (customSources.isEmpty()) {
            item(key = "empty_custom_sources") {
                EmptyStateCard(
                    icon = Icons.Rounded.RssFeed,
                    title = stringResource(R.string.sources_group_custom),
                    subtitle = stringResource(R.string.repo_custom_section_hint),
                    actionLabel = stringResource(R.string.sources_add_source),
                    onAction = onOpenAddSource
                )
            }
        } else {
            items(items = customSources, key = { it.id }) { source ->
                SourceCardItem(
                    source = source,
                    importedCount = configCountsBySourceId[source.id] ?: source.lastFoundCount,
                    language = language,
                    numeralsMode = numeralsMode,
                    onToggleEnabled = { onSetSourceEnabled(source.id, it) },
                    onSyncSingle = { onCollectSingle(source.id) },
                    onEdit = { onRequestEditSource(source) },
                    onDelete = { onRequestDeleteSource(source) }
                )
            }
        }

        if (tgProtoSources.isNotEmpty()) {
            item(key = "header_tgproto") {
                RepoGroupHeader(
                    title = stringResource(R.string.sources_group_tgproto),
                    onSyncRepo = { onCollectRepository(BuiltInRepoId.TGPROTO) }
                )
            }
            items(items = tgProtoSources, key = { it.id }) { source ->
                SourceCardItem(
                    source = source,
                    importedCount = configCountsBySourceId[source.id] ?: source.lastFoundCount,
                    language = language,
                    numeralsMode = numeralsMode,
                    onToggleEnabled = { onSetSourceEnabled(source.id, it) },
                    onSyncSingle = { onCollectSingle(source.id) },
                    onEdit = { onRequestEditSource(source) },
                    onDelete = { onRequestDeleteSource(source) }
                )
            }
        }

        if (barryFarSources.isNotEmpty()) {
            item(key = "header_barryfar") {
                RepoGroupHeader(
                    title = stringResource(R.string.sources_group_barryfar),
                    onSyncRepo = { onCollectRepository(BuiltInRepoId.BARRYFAR) }
                )
            }
            items(items = barryFarSources, key = { it.id }) { source ->
                SourceCardItem(
                    source = source,
                    importedCount = configCountsBySourceId[source.id] ?: source.lastFoundCount,
                    language = language,
                    numeralsMode = numeralsMode,
                    onToggleEnabled = { onSetSourceEnabled(source.id, it) },
                    onSyncSingle = { onCollectSingle(source.id) },
                    onEdit = { onRequestEditSource(source) },
                    onDelete = { onRequestDeleteSource(source) }
                )
            }
        }

        if (igareckSources.isNotEmpty()) {
            item(key = "header_igareck") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RepoGroupHeader(
                        title = stringResource(R.string.sources_group_igareck),
                        onSyncRepo = { onCollectRepository(BuiltInRepoId.IGARECK) }
                    )
                    Text(
                        text = stringResource(R.string.sources_igareck_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(items = igareckSources, key = { it.id }) { source ->
                SourceCardItem(
                    source = source,
                    importedCount = configCountsBySourceId[source.id] ?: source.lastFoundCount,
                    language = language,
                    numeralsMode = numeralsMode,
                    onToggleEnabled = { onSetSourceEnabled(source.id, it) },
                    onSyncSingle = { onCollectSingle(source.id) },
                    onEdit = { onRequestEditSource(source) },
                    onDelete = { onRequestDeleteSource(source) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuiltInRepositoryCard(
    repoId: BuiltInRepoId,
    title: String,
    description: String,
    feeds: List<ConfigSource>,
    configCountsBySourceId: Map<Long, Int>,
    settings: UserSettings,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onToggleSelected: (Boolean) -> Unit,
    onSyncRepository: () -> Unit
) {
    val context = LocalContext.current
    val pulse = LocalPulseColors.current
    val isEffectiveEnabled = BuiltInRepositoryRegistry.isRepositorySelected(repoId, settings)
    val isIndividuallyChecked = settings.selectedBuiltInRepos.contains(repoId.key)
    val enabledFeedsCount = feeds.count { it.isEnabled }
    val dbConfigCount = feeds.sumOf { feed ->
        configCountsBySourceId[feed.id] ?: feed.lastFoundCount
    }
    val latestUpdateMs = feeds.mapNotNull { it.lastUpdatedAtMs }.maxOrNull()

    val enabledFeedsStr = NumberFormatter.formatInteger(enabledFeedsCount.toLong(), language, numeralsMode)
    val totalFeedsStr = NumberFormatter.formatInteger(feeds.size.toLong(), language, numeralsMode)
    val configsStr = NumberFormatter.formatInteger(dbConfigCount.toLong(), language, numeralsMode)
    val updatedStr = latestUpdateMs?.let { ts ->
        stringResource(
            R.string.sources_last_updated,
            NumberFormatter.formatRelativeTime(context, ts, language = language, numeralsMode = numeralsMode)
        )
    } ?: stringResource(R.string.sources_never_updated)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            width = if (isEffectiveEnabled) 1.2.dp else 1.dp,
            color = if (isEffectiveEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("repo_card_${repoId.key}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            color = if (isEffectiveEnabled) pulse.healthyContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (isEffectiveEnabled) pulse.onHealthyContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (isEffectiveEnabled) R.string.repo_status_enabled else R.string.repo_status_disabled
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = if (settings.useAllRepositories) true else isIndividuallyChecked,
                    onCheckedChange = onToggleSelected,
                    modifier = Modifier.testTag("repo_toggle_${repoId.key}")
                )
            }

            if (settings.useAllRepositories) {
                Text(
                    text = stringResource(R.string.repo_mode_included_all),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.repo_card_feeds_count, enabledFeedsStr, totalFeedsStr),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "• ${stringResource(R.string.repo_card_configs_count, configsStr)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text(
                        text = updatedStr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = onSyncRepository,
                    enabled = enabledFeedsCount > 0,
                    modifier = Modifier.testTag("repo_sync_${repoId.key}")
                ) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.servers_repo_sync_repo), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun RepoGroupHeader(
    title: String,
    onSyncRepo: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        if (onSyncRepo != null) {
            OutlinedButton(
                onClick = onSyncRepo,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.servers_repo_sync_repo), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SourceCardItem(
    source: ConfigSource,
    importedCount: Int,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    onToggleEnabled: (Boolean) -> Unit,
    onSyncSingle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val pulse = LocalPulseColors.current
    val typeRes = when (source.type) {
        SourceType.TELEGRAM_CHANNEL -> R.string.source_type_telegram
        SourceType.SUBSCRIPTION_URL -> R.string.source_type_subscription
        SourceType.RAW_URL -> R.string.source_type_raw
        SourceType.CUSTOM_BACKEND -> R.string.source_type_backend
        SourceType.MANUAL_CLIPBOARD, SourceType.MANUAL_QR, SourceType.MANUAL_FILE -> R.string.source_type_manual
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("source_card_${source.id}"),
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = stringResource(typeRes),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        if (source.isBuiltIn) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sources_built_in_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        ContentDirectionText(
                            text = source.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    LtrText(
                        text = source.location,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = source.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("source_toggle_${source.id}")
                )
            }

            if (!source.lastError.isNullOrBlank()) {
                Surface(
                    color = pulse.dangerContainer,
                    contentColor = pulse.onDangerContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = formatSourceErrorLogCode(context, source.lastError),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val foundStr = NumberFormatter.formatInteger(importedCount.toLong(), language, numeralsMode)
                val updatedStr = source.lastUpdatedAtMs?.let { ts ->
                    stringResource(
                        R.string.sources_last_updated,
                        NumberFormatter.formatRelativeTime(context, ts, language = language, numeralsMode = numeralsMode)
                    )
                } ?: stringResource(R.string.sources_never_updated)

                Text(
                    text = "${stringResource(R.string.sources_configs_found, foundStr)} • $updatedStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row {
                    IconButton(onClick = onSyncSingle, modifier = Modifier.testTag("source_refresh_${source.id}")) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.sources_refresh_one_cd))
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("source_edit_${source.id}")) {
                        Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.sources_edit_cd))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("source_delete_${source.id}")) {
                        Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.sources_delete_cd))
                    }
                }
            }
        }
    }
}

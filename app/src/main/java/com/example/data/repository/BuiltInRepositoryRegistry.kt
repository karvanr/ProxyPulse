package com.example.data.repository

import com.example.data.preferences.UserSettings
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import java.util.Locale

enum class BuiltInRepoId(
    val key: String,
    val groupName: String,
    val repoUrl: String,
    val licenseName: String? = null
) {
    TGPROTO(
        key = "tgproto",
        groupName = SourceRepository.GROUP_TGPROTO,
        repoUrl = "https://github.com/Surfboardv2ray/TGProto"
    ),
    BARRYFAR(
        key = "barryfar",
        groupName = SourceRepository.GROUP_BARRYFAR,
        repoUrl = "https://github.com/barry-far/V2ray-config"
    ),
    IGARECK(
        key = "igareck",
        groupName = SourceRepository.GROUP_IGARECK,
        repoUrl = "https://github.com/igareck/vpn-configs-for-russia",
        licenseName = "GPL-3.0"
    );

    companion object {
        fun fromKey(key: String?): BuiltInRepoId? {
            if (key.isNullOrBlank()) return null
            val normalized = key.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.key == normalized }
        }

        fun fromGroupName(groupName: String?): BuiltInRepoId? {
            if (groupName.isNullOrBlank()) return null
            val normalized = groupName.trim()
            return entries.firstOrNull { it.groupName.equals(normalized, ignoreCase = true) }
        }

        fun defaultSelectedKeys(): Set<String> = entries.mapTo(LinkedHashSet()) { it.key }
    }
}

/**
 * Evaluates repository-level selection rules across built-in GitHub repositories,
 * custom user sources, and manual proxy configurations.
 */
object BuiltInRepositoryRegistry {

    fun inferRepoForSource(source: ConfigSource): BuiltInRepoId? {
        BuiltInRepoId.fromGroupName(source.builtInGroup)?.let { return it }
        if (!source.isBuiltIn) return null
        val loc = source.location.lowercase(Locale.ROOT)
        return when {
            loc.contains("surfboardv2ray/tgproto") -> BuiltInRepoId.TGPROTO
            loc.contains("barry-far/v2ray-config") -> BuiltInRepoId.BARRYFAR
            loc.contains("igareck/vpn-configs-for-russia") -> BuiltInRepoId.IGARECK
            else -> null
        }
    }

    fun isRepositorySelected(repoId: BuiltInRepoId, settings: UserSettings): Boolean {
        return settings.useAllRepositories || repoId.key in settings.selectedBuiltInRepos
    }

    fun isSourceEligibleForSync(source: ConfigSource, settings: UserSettings): Boolean {
        if (!source.isEnabled) return false
        val repoId = inferRepoForSource(source) ?: return true
        return isRepositorySelected(repoId, settings)
    }

    fun isConfigEligible(
        config: ProxyConfig,
        sourcesById: Map<Long, ConfigSource>,
        settings: UserSettings
    ): Boolean {
        if (!config.isEnabled) return false
        val sourceId = config.sourceId ?: return true
        val source = sourcesById[sourceId] ?: return true
        val repoId = inferRepoForSource(source)
        return if (repoId != null) {
            source.isEnabled && isRepositorySelected(repoId, settings)
        } else {
            source.isEnabled
        }
    }

    fun filterEligibleConfigs(
        configs: List<ProxyConfig>,
        sources: Collection<ConfigSource>,
        settings: UserSettings
    ): List<ProxyConfig> {
        if (configs.isEmpty()) return emptyList()
        val sourcesById = sources.associateBy { it.id }
        return configs.filter { isConfigEligible(it, sourcesById, settings) }
    }
}

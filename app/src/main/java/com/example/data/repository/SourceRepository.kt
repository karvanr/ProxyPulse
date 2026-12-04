package com.example.data.repository

import com.example.data.collector.SubscriptionCollector
import com.example.data.collector.TelegramHtmlParser
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.mapper.toDomain
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.domain.collector.CollectionError
import com.example.domain.model.ConfigSource
import com.example.domain.model.SourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages CRUD, location normalization, and enable/disable state for config sources
 * (built-in TGProto / Barry-far feeds, Telegram channels, subscription URLs, raw URLs, custom backends).
 */
@Singleton
class SourceRepository private constructor(
    private val sourceDao: ConfigSourceDao,
    private val userPreferencesRepository: UserPreferencesRepository?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) {
    @Inject
    constructor(
        sourceDao: ConfigSourceDao,
        userPreferencesRepository: UserPreferencesRepository
    ) : this(
        sourceDao = sourceDao,
        userPreferencesRepository = userPreferencesRepository,
        marker = Unit
    )

    constructor(sourceDao: ConfigSourceDao) : this(
        sourceDao = sourceDao,
        userPreferencesRepository = null,
        marker = Unit
    )

    suspend fun initializeBuiltInSources(forceRestoreMissing: Boolean = false) {
        val prefs = userPreferencesRepository
        val settings = prefs?.getCurrentSettings()
        val alreadySeeded = settings?.builtInSourcesSeeded ?: false
        val seededGroups = settings?.seededBuiltInGroups ?: emptySet()
        val builtIns = builtInDefinitions()

        // Ensure any previously seeded built-in rows retain their built-in badges/groups after DB upgrade.
        for (source in builtIns) {
            sourceDao.markBuiltInMetadata(
                location = source.location,
                isBuiltIn = true,
                builtInGroup = source.builtInGroup
            )
        }

        val allGroups = builtIns.mapNotNull { it.builtInGroup }.toSet()
        val missingGroups = allGroups - seededGroups

        if (alreadySeeded && !forceRestoreMissing && missingGroups.isEmpty()) {
            return
        }

        val toInsert = if (!alreadySeeded || forceRestoreMissing) {
            builtIns
        } else {
            builtIns.filter { it.builtInGroup in missingGroups }
        }

        for (source in toInsert) {
            sourceDao.insertIgnore(source.toEntity())
        }

        val updatedSeededGroups = seededGroups + toInsert.mapNotNull { it.builtInGroup }
        prefs?.markBuiltInGroupsSeeded(updatedSeededGroups)
    }

    fun observeAllSources(): Flow<List<ConfigSource>> =
        sourceDao.observeAllSources().map { entities -> entities.map { it.toDomain() } }

    suspend fun getEnabledSources(): List<ConfigSource> =
        sourceDao.getEnabledSources().map { it.toDomain() }

    suspend fun getById(id: Long): ConfigSource? =
        sourceDao.getById(id)?.toDomain()

    suspend fun addTelegramSource(
        channelInput: String,
        displayName: String? = null,
        maxPages: Int = 3,
        recentLimit: Int = 60
    ): Result<ConfigSource> {
        val target = TelegramHtmlParser.normalizeChannel(channelInput)
            ?: return Result.failure(IllegalArgumentException("Invalid Telegram channel"))

        val existing = sourceDao.getByLocation(target.baseWebUrl)
        if (existing != null) {
            return Result.failure(DuplicateSourceException(existing.name))
        }

        val effectiveName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "@${target.username}"
        val source = ConfigSource(
            name = effectiveName,
            type = SourceType.TELEGRAM_CHANNEL,
            location = target.baseWebUrl,
            isEnabled = true,
            telegramMaxPages = maxPages.coerceIn(1, 20),
            telegramRecentLimit = recentLimit.coerceIn(1, 1000)
        )
        val id = sourceDao.insertIgnore(source.toEntity())
        if (id <= 0L) {
            return Result.failure(DuplicateSourceException(effectiveName))
        }
        return Result.success(source.copy(id = id))
    }

    suspend fun addUrlSource(
        urlInput: String,
        type: SourceType = SourceType.SUBSCRIPTION_URL,
        displayName: String? = null
    ): Result<ConfigSource> {
        require(type == SourceType.SUBSCRIPTION_URL || type == SourceType.RAW_URL || type == SourceType.CUSTOM_BACKEND) {
            "Unsupported URL source type: $type"
        }
        val normalized = when (val validation = SubscriptionCollector.validateAndNormalizeUrl(urlInput, type)) {
            is SubscriptionCollector.UrlValidationResult.Valid -> validation.normalizedUrl
            is SubscriptionCollector.UrlValidationResult.Invalid -> {
                return if (validation.error == CollectionError.CleartextHttpNotAllowed) {
                    Result.failure(CleartextHttpException())
                } else {
                    Result.failure(IllegalArgumentException("Invalid URL"))
                }
            }
        }

        val existing = sourceDao.getByLocation(normalized)
        if (existing != null) {
            return Result.failure(DuplicateSourceException(existing.name))
        }

        val defaultName = normalized.substringAfter("://").substringBefore('/').ifBlank { normalized }
        val effectiveName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName
        val source = ConfigSource(
            name = effectiveName,
            type = type,
            location = normalized,
            isEnabled = true
        )
        val id = sourceDao.insertIgnore(source.toEntity())
        if (id <= 0L) {
            return Result.failure(DuplicateSourceException(effectiveName))
        }
        return Result.success(source.copy(id = id))
    }

    suspend fun updateTelegramSettings(
        sourceId: Long,
        displayName: String,
        maxPages: Int,
        recentLimit: Int
    ): Boolean {
        val current = sourceDao.getById(sourceId) ?: return false
        sourceDao.updateSourceDetails(
            id = sourceId,
            name = displayName.trim().ifEmpty { current.name },
            location = current.location,
            telegramMaxPages = maxPages.coerceIn(1, 20),
            telegramRecentLimit = recentLimit.coerceIn(1, 1000)
        )
        return true
    }

    suspend fun updateUrlSourceDetails(
        sourceId: Long,
        displayName: String,
        urlInput: String
    ): Result<Boolean> {
        val current = sourceDao.getById(sourceId) ?: return Result.success(false)
        val normalized = when (val validation = SubscriptionCollector.validateAndNormalizeUrl(urlInput, current.type)) {
            is SubscriptionCollector.UrlValidationResult.Valid -> validation.normalizedUrl
            is SubscriptionCollector.UrlValidationResult.Invalid -> {
                return if (validation.error == CollectionError.CleartextHttpNotAllowed) {
                    Result.failure(CleartextHttpException())
                } else {
                    Result.failure(IllegalArgumentException("Invalid URL"))
                }
            }
        }
        val collision = sourceDao.getByLocation(normalized)
        if (collision != null && collision.id != sourceId) {
            return Result.failure(DuplicateSourceException(collision.name))
        }
        sourceDao.updateSourceDetails(
            id = sourceId,
            name = displayName.trim().ifEmpty { current.name },
            location = normalized,
            telegramMaxPages = current.telegramMaxPages,
            telegramRecentLimit = current.telegramRecentLimit
        )
        return Result.success(true)
    }

    suspend fun setEnabled(sourceId: Long, enabled: Boolean) {
        sourceDao.setEnabled(sourceId, enabled)
    }

    suspend fun deleteSource(sourceId: Long) {
        sourceDao.deleteById(sourceId)
    }

    suspend fun recordCollectionStats(
        sourceId: Long,
        updatedAtMs: Long,
        foundCount: Int,
        errorCode: String?
    ) {
        sourceDao.updateSourceStats(
            id = sourceId,
            lastUpdatedAtMs = updatedAtMs,
            lastFoundCount = foundCount,
            lastError = errorCode
        )
    }

    class DuplicateSourceException(val existingName: String) : IllegalStateException("Duplicate source: $existingName")
    class CleartextHttpException : IllegalArgumentException("Cleartext HTTP is blocked by network security policy; use HTTPS")

    companion object {
        const val GROUP_TGPROTO = "TGProto"
        const val GROUP_BARRYFAR = "Barry-far V2ray Config"
        const val GROUP_IGARECK = "Igareck VPN Configs"

        fun builtInDefinitions(): List<ConfigSource> = listOf(
            ConfigSource(
                name = "TGProto - All Proxies",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_TGPROTO
            ),
            ConfigSource(
                name = "TGProto - Tested Proxies",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies-tested.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_TGPROTO
            ),
            ConfigSource(
                name = "Barry-far Sub 1",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub1.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 2",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub2.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 3",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub3.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 4",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub4.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 5",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub5.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 6",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub6.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 7",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub7.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Sub 8",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub8.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far VLESS",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/vless.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far VMess",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/vmess.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Trojan",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/trojan.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far Shadowsocks",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/ss.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            ConfigSource(
                name = "Barry-far ShadowsocksR",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/ssr.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_BARRYFAR
            ),
            // Igareck VPN Configs (GPL-3.0, Iran BLACK LIST feeds only)
            ConfigSource(
                name = "Igareck - BLACK VLESS Mobile",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
                isEnabled = true,
                isBuiltIn = true,
                builtInGroup = GROUP_IGARECK
            ),
            ConfigSource(
                name = "Igareck - BLACK VLESS Full",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_IGARECK
            ),
            ConfigSource(
                name = "Igareck - BLACK Shadowsocks + All",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_SS%2BAll_RUS.txt",
                isEnabled = false,
                isBuiltIn = true,
                builtInGroup = GROUP_IGARECK
            )
        )
    }

    suspend fun getEffectiveEnabledSources(settings: com.example.data.preferences.UserSettings): List<ConfigSource> {
        val allEntities = sourceDao.getAllSources()
        return allEntities.map { it.toDomain() }
            .filter { BuiltInRepositoryRegistry.isSourceEligibleForSync(it, settings) }
    }

    suspend fun getEnabledSourcesForRepository(repoId: BuiltInRepoId): List<ConfigSource> {
        val allEntities = sourceDao.getAllSources()
        return allEntities.map { it.toDomain() }
            .filter { source ->
                source.isEnabled && BuiltInRepositoryRegistry.inferRepoForSource(source) == repoId
            }
    }
}

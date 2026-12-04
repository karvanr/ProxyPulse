package com.example.data.repository

import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.mapper.toDomain
import com.example.data.local.mapper.toEntity
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TestResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProxyRepository(
    private val configDao: ProxyConfigDao,
    private val sourceDao: ConfigSourceDao,
    private val testResultDao: TestResultDao,
    private val tombstoneDao: RemovedConfigTombstoneDao,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    @Inject
    constructor(
        configDao: ProxyConfigDao,
        sourceDao: ConfigSourceDao,
        testResultDao: TestResultDao,
        tombstoneDao: RemovedConfigTombstoneDao
    ) : this(
        configDao = configDao,
        sourceDao = sourceDao,
        testResultDao = testResultDao,
        tombstoneDao = tombstoneDao,
        clockMs = { System.currentTimeMillis() }
    )

    fun observeAllConfigs(): Flow<List<ProxyConfig>> =
        configDao.observeAllConfigs().map { list -> list.map { it.toDomain() } }

    fun observeFavorites(): Flow<List<ProxyConfig>> =
        configDao.observeFavorites().map { list -> list.map { it.toDomain() } }

    fun observeConfig(id: Long): Flow<ProxyConfig?> =
        configDao.observeById(id).map { it?.toDomain() }

    fun observeAllSources(): Flow<List<ConfigSource>> =
        sourceDao.observeAllSources().map { list -> list.map { it.toDomain() } }

    fun observeTestHistory(configId: Long, limit: Int = 30): Flow<List<TestResult>> =
        testResultDao.observeHistoryForConfig(configId, limit).map { list -> list.map { it.toDomain() } }

    suspend fun getAllNormalizedHashes(): List<String> = configDao.getAllNormalizedHashes()

    data class InsertBatchResult(
        val insertedCount: Int,
        val insertedIds: List<Long>
    )

    suspend fun insertConfigsDeduplicated(configs: List<ProxyConfig>): Int =
        insertConfigsDeduplicatedWithIds(configs).insertedCount

    suspend fun insertConfigsDeduplicatedWithIds(configs: List<ProxyConfig>): InsertBatchResult {
        if (configs.isEmpty()) return InsertBatchResult(0, emptyList())
        val nowMs = clockMs()
        val cutoffMs = nowMs - TOMBSTONE_TTL_MS
        tombstoneDao.deleteExpired(cutoffMs)
        val tombstonedHashes = tombstoneDao.getActiveHashes(cutoffMs).toHashSet()
        val allowed = if (tombstonedHashes.isEmpty()) {
            configs
        } else {
            configs.filterNot { it.normalizedHash in tombstonedHashes }
        }
        if (allowed.isEmpty()) return InsertBatchResult(0, emptyList())
        val results = configDao.insertIgnore(allowed.map { it.toEntity() })
        val insertedIds = results.filter { it > 0L }
        return InsertBatchResult(insertedCount = insertedIds.size, insertedIds = insertedIds)
    }

    suspend fun getUntestedCompatibleIds(settings: com.example.data.preferences.UserSettings? = null): List<Long> {
        val raw = configDao.getUntestedEnabled().asSequence().map { it.toDomain() }.toList()
        val compatible = raw.filter { com.example.core.proxy.SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        val filtered = if (settings != null) {
            val sources = sourceDao.getAllSources().map { it.toDomain() }
            BuiltInRepositoryRegistry.filterEligibleConfigs(compatible, sources, settings)
        } else {
            compatible
        }
        return filtered.map { it.id }
    }

    suspend fun getEnabledConfigsSnapshot(settings: com.example.data.preferences.UserSettings? = null): List<ProxyConfig> {
        val raw = configDao.getEnabledOrderedByBest().map { it.toDomain() }
        val compatible = raw.filter { com.example.core.proxy.SingBoxConfigBuilder.isConfigEngineCompatible(it) }
        return if (settings != null) {
            val sources = sourceDao.getAllSources().map { it.toDomain() }
            BuiltInRepositoryRegistry.filterEligibleConfigs(compatible, sources, settings)
        } else {
            compatible
        }
    }

    suspend fun setFavorite(id: Long, favorite: Boolean) = configDao.setFavorite(id, favorite)

    suspend fun setEnabled(id: Long, enabled: Boolean) = configDao.setEnabled(id, enabled)

    suspend fun updateRemark(id: Long, newRemark: String) = configDao.updateRemark(id, newRemark)

    suspend fun deleteConfigs(ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(500).forEach { chunk ->
            configDao.deleteByIds(chunk)
        }
    }

    suspend fun deleteDeadConfigs(): Int = configDao.deleteStaleUnfavorited(1)

    suspend fun resolveMissingHostCountries(
        resolver: com.example.domain.collector.IpCountryResolver
    ): Int {
        val configs = configDao.getEnabledOrderedByBest().map { it.toDomain() }
        val targets = configs.filter { it.hostCountryCode.isNullOrBlank() && it.countryCode.isNullOrBlank() }
        var resolvedCount = 0
        for (cfg in targets) {
            val code = resolver.resolveCountryCode(cfg.server) ?: continue
            val flag = com.example.domain.parser.CountryFlagDetector.flagForCountryCode(code)
            if (flag != null) {
                configDao.updateHostCountry(cfg.id, code, flag)
                resolvedCount++
            }
        }
        return resolvedCount
    }

    fun observeRecentTestResults(limit: Int = 200): Flow<List<TestResult>> =
        testResultDao.observeRecentResults(limit).map { list -> list.map { it.toDomain() } }

    suspend fun clearTestHistory(): Int = testResultDao.deleteAll()

    suspend fun clearTombstones(): Int = tombstoneDao.deleteAll()

    suspend fun addSource(source: ConfigSource): Long = sourceDao.insertIgnore(source.toEntity())

    suspend fun setSourceEnabled(id: Long, enabled: Boolean) = sourceDao.setEnabled(id, enabled)

    suspend fun deleteSource(id: Long) = sourceDao.deleteById(id)

    suspend fun recordTestResult(result: TestResult, keepLastN: Int = 30) {
        testResultDao.insert(result.toEntity())
        testResultDao.trimHistoryForConfig(result.configId, keepLastN)
    }

    companion object {
        const val TOMBSTONE_TTL_DAYS = 7L
        const val TOMBSTONE_TTL_MS = TOMBSTONE_TTL_DAYS * 24L * 60L * 60L * 1000L
    }
}

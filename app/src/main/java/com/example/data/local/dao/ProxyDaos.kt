package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.IpGeolocationCacheEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.RemovedConfigTombstoneEntity
import com.example.data.local.entity.TelegramProxyEntity
import com.example.data.local.entity.TestResultEntity
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyConfigDao {
    @Query("SELECT * FROM proxy_configs ORDER BY healthScore DESC, lastLatencyMs ASC, discoveredAtMs DESC")
    fun observeAllConfigs(): Flow<List<ProxyConfigEntity>>

    @Query("SELECT * FROM proxy_configs WHERE isFavorite = 1 ORDER BY healthScore DESC, lastLatencyMs ASC")
    fun observeFavorites(): Flow<List<ProxyConfigEntity>>

    @Query("SELECT * FROM proxy_configs WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<ProxyConfigEntity?>

    @Query("SELECT * FROM proxy_configs WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ProxyConfigEntity?

    @Query("SELECT * FROM proxy_configs WHERE isEnabled = 1 ORDER BY healthScore DESC, lastLatencyMs ASC")
    suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity>

    @Query("SELECT * FROM proxy_configs WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity>

    @Query("SELECT normalizedHash FROM proxy_configs")
    suspend fun getAllNormalizedHashes(): List<String>

    @Query("SELECT * FROM proxy_configs WHERE isEnabled = 1 AND lastTestedAtMs IS NULL ORDER BY discoveredAtMs DESC")
    suspend fun getUntestedEnabled(): List<ProxyConfigEntity> = emptyList()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long

    @Update
    suspend fun update(config: ProxyConfigEntity)

    @Query(
        """
        UPDATE proxy_configs
        SET lastTestedAtMs = :lastTestedAtMs,
            lastLatencyMs = :lastLatencyMs,
            lastDownloadSpeedMbps = COALESCE(:lastDownloadSpeedMbps, lastDownloadSpeedMbps),
            consecutiveFailures = :consecutiveFailures,
            lastCountedFailureAtMs = :lastCountedFailureAtMs,
            healthScore = :healthScore
        WHERE id = :id
        """
    )
    suspend fun updateTestMetrics(
        id: Long,
        lastTestedAtMs: Long,
        lastLatencyMs: Int?,
        lastDownloadSpeedMbps: Double?,
        consecutiveFailures: Int,
        lastCountedFailureAtMs: Long?,
        healthScore: Int
    )

    @Query(
        """
        UPDATE proxy_configs
        SET lastTestedAtMs = :lastTestedAtMs,
            lastLatencyMs = :lastLatencyMs,
            lastDownloadSpeedMbps = COALESCE(:lastDownloadSpeedMbps, lastDownloadSpeedMbps),
            lastUploadSpeedMbps = COALESCE(:lastUploadSpeedMbps, lastUploadSpeedMbps),
            packetLossPercent = :packetLossPercent,
            verificationStatus = :verificationStatus,
            consecutiveFailures = :consecutiveFailures,
            lastCountedFailureAtMs = :lastCountedFailureAtMs,
            healthScore = :healthScore
        WHERE id = :id
        """
    )
    suspend fun updateTestMetricsExtended(
        id: Long,
        lastTestedAtMs: Long,
        lastLatencyMs: Int?,
        lastDownloadSpeedMbps: Double?,
        lastUploadSpeedMbps: Double?,
        packetLossPercent: Double?,
        verificationStatus: VerificationStatus,
        consecutiveFailures: Int,
        lastCountedFailureAtMs: Long?,
        healthScore: Int
    ) {
        updateTestMetrics(
            id = id,
            lastTestedAtMs = lastTestedAtMs,
            lastLatencyMs = lastLatencyMs,
            lastDownloadSpeedMbps = lastDownloadSpeedMbps,
            consecutiveFailures = consecutiveFailures,
            lastCountedFailureAtMs = lastCountedFailureAtMs,
            healthScore = healthScore
        )
    }

    @Query(
        """
        UPDATE proxy_configs
        SET countryCode = COALESCE(countryCode, :hostCountryCode),
            countryFlag = COALESCE(countryFlag, :hostCountryFlag),
            hostCountryCode = :hostCountryCode,
            hostCountryFlag = :hostCountryFlag
        WHERE id = :id
        """
    )
    suspend fun updateHostCountry(
        id: Long,
        hostCountryCode: String?,
        hostCountryFlag: String?
    ) {
    }

    @Query("UPDATE proxy_configs SET remark = :newRemark WHERE id = :id")
    suspend fun updateRemark(id: Long, newRemark: String)

    @Query("UPDATE proxy_configs SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE proxy_configs SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM proxy_configs WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query(
        """
        SELECT * FROM proxy_configs
        WHERE id IN (:testedIds)
          AND consecutiveFailures >= :threshold
          AND isFavorite = 0
        """
    )
    suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity>

    @Query("DELETE FROM proxy_configs WHERE consecutiveFailures >= :threshold AND isFavorite = 0")
    suspend fun deleteStaleUnfavorited(threshold: Int): Int
}

@Dao
interface ConfigSourceDao {
    @Query("SELECT * FROM config_sources ORDER BY createdAtMs DESC")
    fun observeAllSources(): Flow<List<ConfigSourceEntity>>

    @Query("SELECT * FROM config_sources WHERE isEnabled = 1")
    suspend fun getEnabledSources(): List<ConfigSourceEntity>

    @Query("SELECT * FROM config_sources ORDER BY createdAtMs DESC")
    suspend fun getAllSources(): List<ConfigSourceEntity> = getEnabledSources()

    @Query("SELECT * FROM config_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ConfigSourceEntity?

    @Query("SELECT * FROM config_sources WHERE location = :location LIMIT 1")
    suspend fun getByLocation(location: String): ConfigSourceEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(source: ConfigSourceEntity): Long

    @Update
    suspend fun update(source: ConfigSourceEntity)

    @Query("UPDATE config_sources SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query(
        """
        UPDATE config_sources
        SET lastUpdatedAtMs = :lastUpdatedAtMs,
            lastFoundCount = :lastFoundCount,
            lastError = :lastError
        WHERE id = :id
        """
    )
    suspend fun updateSourceStats(
        id: Long,
        lastUpdatedAtMs: Long,
        lastFoundCount: Int,
        lastError: String?
    )

    @Query(
        """
        UPDATE config_sources
        SET name = :name,
            location = :location,
            telegramMaxPages = :telegramMaxPages,
            telegramRecentLimit = :telegramRecentLimit
        WHERE id = :id
        """
    )
    suspend fun updateSourceDetails(
        id: Long,
        name: String,
        location: String,
        telegramMaxPages: Int,
        telegramRecentLimit: Int
    )

    @Query("UPDATE config_sources SET isBuiltIn = :isBuiltIn, builtInGroup = :builtInGroup WHERE location = :location")
    suspend fun markBuiltInMetadata(location: String, isBuiltIn: Boolean, builtInGroup: String?) {}

    @Query("DELETE FROM config_sources WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface TestResultDao {
    @Query("SELECT * FROM test_results WHERE configId = :configId ORDER BY testedAtMs DESC LIMIT :limit")
    fun observeHistoryForConfig(configId: Long, limit: Int = 30): Flow<List<TestResultEntity>>

    @Query("SELECT * FROM test_results WHERE configId = :configId ORDER BY testedAtMs DESC LIMIT :limit")
    suspend fun getRecentHistoryForConfig(configId: Long, limit: Int = 20): List<TestResultEntity>

    @Insert
    suspend fun insert(result: TestResultEntity): Long

    @Query("SELECT * FROM test_results ORDER BY testedAtMs DESC LIMIT :limit")
    fun observeRecentResults(limit: Int = 200): Flow<List<TestResultEntity>>

    @Query("DELETE FROM test_results")
    suspend fun deleteAll(): Int

    @Query(
        """
        DELETE FROM test_results
        WHERE configId = :configId
          AND id NOT IN (
              SELECT id FROM test_results
              WHERE configId = :configId
              ORDER BY testedAtMs DESC
              LIMIT :keepCount
          )
        """
    )
    suspend fun trimHistoryForConfig(configId: Long, keepCount: Int = 30)
}

@Dao
interface RemovedConfigTombstoneDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<RemovedConfigTombstoneEntity>)

    @Query("SELECT normalizedHash FROM removed_config_tombstones WHERE removedAtMs >= :minValidAtMs")
    suspend fun getActiveHashes(minValidAtMs: Long): List<String>

    @Query("DELETE FROM removed_config_tombstones WHERE removedAtMs < :minValidAtMs")
    suspend fun deleteExpired(minValidAtMs: Long): Int

    @Query("DELETE FROM removed_config_tombstones")
    suspend fun deleteAll(): Int
}

@Dao
interface TelegramProxyDao {
    @Query("SELECT * FROM telegram_proxies ORDER BY isReachable DESC, lastLatencyMs ASC, discoveredAtMs DESC")
    fun observeAll(): Flow<List<TelegramProxyEntity>>

    @Query("SELECT * FROM telegram_proxies WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TelegramProxyEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(items: List<TelegramProxyEntity>): List<Long>

    @Query(
        """
        UPDATE telegram_proxies
        SET lastCheckedAtMs = :checkedAtMs,
            lastLatencyMs = :latencyMs,
            isReachable = :reachable
        WHERE id = :id
        """
    )
    suspend fun updateCheckResult(id: Long, checkedAtMs: Long, latencyMs: Int?, reachable: Boolean)

    @Query("DELETE FROM telegram_proxies WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM telegram_proxies")
    suspend fun deleteAll(): Int
}

@Dao
interface IpGeolocationCacheDao {
    @Query("SELECT * FROM ip_geolocation_cache WHERE ip = :ip LIMIT 1")
    suspend fun getByIp(ip: String): IpGeolocationCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: IpGeolocationCacheEntity)

    @Query("DELETE FROM ip_geolocation_cache WHERE resolvedAtMs < :minResolvedAtMs")
    suspend fun deleteExpired(minResolvedAtMs: Long): Int
}

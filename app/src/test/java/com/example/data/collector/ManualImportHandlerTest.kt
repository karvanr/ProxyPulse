package com.example.data.collector

import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.TestResultEntity
import com.example.data.repository.ProxyRepository
import com.example.testing.InMemoryTombstoneDao
import com.example.domain.collector.CollectionError
import com.example.domain.collector.NoOpIpCountryResolver
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualImportHandlerTest {

    @Test
    fun `importQrPayload detects standalone subscription URL and parses direct proxy links`() = runTest {
        val insertedConfigs = mutableListOf<ProxyConfigEntity>()
        val repo = createRepo(insertedConfigs)
        val handler = ManualImportHandler(
            fileUriReader = object : FileUriReader {
                override suspend fun readText(uriString: String, maxBytes: Long): Result<String> =
                    Result.failure(IllegalStateException("unused"))
            },
            proxyRepository = repo,
            ipCountryResolver = NoOpIpCountryResolver
        )

        val subOutcome = handler.importQrPayload("https://example.com/sub.txt")
        assertEquals("https://example.com/sub.txt", subOutcome.detectedSubscriptionUrl)
        assertEquals(0, subOutcome.newlyAddedCount)

        val linkOutcome = handler.importText("vless://11111111-1111-1111-1111-111111111111@host.com:443?security=tls#Clipboard")
        assertNull(linkOutcome.error)
        assertNull(linkOutcome.detectedSubscriptionUrl)
        assertEquals(1, linkOutcome.newlyAddedCount)
        assertEquals(1, insertedConfigs.size)
    }

    @Test
    fun `importFromFileUriString handles success and payload-too-large errors`() = runTest {
        val insertedConfigs = mutableListOf<ProxyConfigEntity>()
        val repo = createRepo(insertedConfigs)
        val reader = object : FileUriReader {
            override suspend fun readText(uriString: String, maxBytes: Long): Result<String> = when (uriString) {
                "content://ok" -> Result.success("trojan://secret@file.example.com:443#FromFile")
                "content://huge" -> Result.failure(PayloadTooLargeException())
                else -> Result.failure(IllegalStateException("missing"))
            }
        }
        val handler = ManualImportHandler(reader, repo, NoOpIpCountryResolver)

        val ok = handler.importFromFileUriString("content://ok")
        assertNull(ok.error)
        assertEquals(1, ok.newlyAddedCount)

        val huge = handler.importFromFileUriString("content://huge")
        assertEquals(CollectionError.PayloadTooLarge, huge.error)

        val missing = handler.importFromFileUriString("content://missing")
        assertEquals(CollectionError.FileReadFailed, missing.error)
    }

    private fun createRepo(store: MutableList<ProxyConfigEntity>): ProxyRepository {
        val configDao = object : ProxyConfigDao {
            override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = emptyFlow()
            override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
            override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
            override suspend fun getById(id: Long): ProxyConfigEntity? = null
            override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> = emptyList()
            override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> = emptyList()
            override suspend fun getAllNormalizedHashes(): List<String> = store.map { it.normalizedHash }
            override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> = emptyList()
            override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> {
                var id = store.size + 1L
                return configs.map { entity ->
                    if (store.any { it.normalizedHash == entity.normalizedHash }) -1L
                    else {
                        store.add(entity.copy(id = id))
                        id++
                    }
                }
            }
            override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long = -1L
            override suspend fun update(config: ProxyConfigEntity) {}
            override suspend fun updateTestMetrics(
                id: Long,
                lastTestedAtMs: Long,
                lastLatencyMs: Int?,
                lastDownloadSpeedMbps: Double?,
                consecutiveFailures: Int,
                lastCountedFailureAtMs: Long?,
                healthScore: Int
            ) {}
            override suspend fun updateTestMetricsExtended(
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
            ) {}
            override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
            override suspend fun updateRemark(id: Long, newRemark: String) {}
            override suspend fun setFavorite(id: Long, favorite: Boolean) {}
            override suspend fun setEnabled(id: Long, enabled: Boolean) {}
            override suspend fun deleteByIds(ids: List<Long>) {}
            override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> = emptyList()
            override suspend fun deleteStaleUnfavorited(threshold: Int): Int = 0
        }
        val sourceDao = object : ConfigSourceDao {
            override fun observeAllSources(): Flow<List<ConfigSourceEntity>> = emptyFlow()
            override suspend fun getEnabledSources(): List<ConfigSourceEntity> = emptyList()
            override suspend fun getAllSources(): List<ConfigSourceEntity> = emptyList()
            override suspend fun getById(id: Long): ConfigSourceEntity? = null
            override suspend fun getByLocation(location: String): ConfigSourceEntity? = null
            override suspend fun insertIgnore(source: ConfigSourceEntity): Long = 0L
            override suspend fun update(source: ConfigSourceEntity) {}
            override suspend fun setEnabled(id: Long, enabled: Boolean) {}
            override suspend fun updateSourceStats(id: Long, lastUpdatedAtMs: Long, lastFoundCount: Int, lastError: String?) {}
            override suspend fun updateSourceDetails(id: Long, name: String, location: String, telegramMaxPages: Int, telegramRecentLimit: Int) {}
            override suspend fun markBuiltInMetadata(location: String, isBuiltIn: Boolean, builtInGroup: String?) {}
            override suspend fun deleteById(id: Long) {}
        }
        val testDao = object : TestResultDao {
            override fun observeHistoryForConfig(configId: Long, limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
            override suspend fun getRecentHistoryForConfig(configId: Long, limit: Int): List<TestResultEntity> = emptyList()
            override suspend fun insert(result: TestResultEntity): Long = 0L
            override fun observeRecentResults(limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
            override suspend fun deleteAll(): Int = 0
            override suspend fun trimHistoryForConfig(configId: Long, keepCount: Int) {}
        }
        return ProxyRepository(configDao, sourceDao, testDao, InMemoryTombstoneDao())
    }
}

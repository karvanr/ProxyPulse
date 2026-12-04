package com.example.data.repository

import com.example.data.local.entity.ProxyConfigEntity
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.testing.FakeConfigSourceDaoBase
import com.example.testing.FakeProxyConfigDaoBase
import com.example.testing.FakeTestResultDaoBase
import com.example.testing.InMemoryTombstoneDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRepositoryTest {

    @Test
    fun `deleteConfigs chunks ids to at most 500 per query to avoid SQLite bind limit`() = runTest {
        val recordedChunks = mutableListOf<List<Long>>()
        val fakeConfigDao = object : FakeProxyConfigDaoBase() {
            override suspend fun deleteByIds(ids: List<Long>) {
                recordedChunks.add(ids.toList())
            }
        }
        val repo = ProxyRepository(
            configDao = fakeConfigDao,
            sourceDao = FakeConfigSourceDaoBase(),
            testResultDao = FakeTestResultDaoBase(),
            tombstoneDao = InMemoryTombstoneDao()
        )

        repo.deleteConfigs(emptyList())
        assertTrue(recordedChunks.isEmpty())

        val ids = (1L..1250L).toList()
        repo.deleteConfigs(ids)

        assertEquals(3, recordedChunks.size)
        assertEquals(500, recordedChunks[0].size)
        assertEquals(500, recordedChunks[1].size)
        assertEquals(250, recordedChunks[2].size)
        assertEquals(ids, recordedChunks.flatten())
    }

    @Test
    fun `insertConfigsDeduplicated skips tombstoned configs within 7-day TTL and allows after expiry`() = runTest {
        var nowMs = 1_750_000_000_000L
        val stored = mutableListOf<ProxyConfigEntity>()
        var nextId = 1L
        val fakeConfigDao = object : FakeProxyConfigDaoBase() {
            override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> {
                return configs.map { entity ->
                    if (stored.any { it.normalizedHash == entity.normalizedHash }) {
                        -1L
                    } else {
                        val id = nextId++
                        stored.add(entity.copy(id = id))
                        id
                    }
                }
            }
        }
        val tombstoneDao = InMemoryTombstoneDao()
        tombstoneDao.upsertAll(
            listOf(
                com.example.data.local.entity.RemovedConfigTombstoneEntity(
                    normalizedHash = "dead_hash_1",
                    removedAtMs = nowMs - 1_000L
                )
            )
        )

        val repo = ProxyRepository(
            configDao = fakeConfigDao,
            sourceDao = FakeConfigSourceDaoBase(),
            testResultDao = FakeTestResultDaoBase(),
            tombstoneDao = tombstoneDao,
            clockMs = { nowMs }
        )

        val deadConfig = ProxyConfig(
            normalizedHash = "dead_hash_1",
            protocol = ProxyProtocol.VLESS,
            server = "dead.example.com",
            port = 443,
            credential = "uuid",
            transport = TransportType.TCP,
            security = SecurityType.TLS,
            remark = "DeadNode",
            rawUri = "vless://uuid@dead.example.com:443#DeadNode"
        )

        // Within 7-day TTL: must be blocked from re-insertion
        val addedBeforeExpiry = repo.insertConfigsDeduplicated(listOf(deadConfig))
        assertEquals(0, addedBeforeExpiry)
        assertTrue(stored.isEmpty())

        // Advance clock past 7-day TTL: expired tombstone is purged and link may be re-added
        nowMs += ProxyRepository.TOMBSTONE_TTL_MS + 10_000L
        val addedAfterExpiry = repo.insertConfigsDeduplicated(listOf(deadConfig))
        assertEquals(1, addedAfterExpiry)
        assertEquals(1, stored.size)
        assertEquals(0, tombstoneDao.count())
    }
}

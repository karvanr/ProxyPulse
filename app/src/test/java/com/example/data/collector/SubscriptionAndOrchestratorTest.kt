package com.example.data.collector

import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.TestResultEntity
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.testing.InMemoryTombstoneDao
import com.example.domain.collector.CollectionError
import com.example.domain.collector.CollectionProgress
import com.example.domain.collector.IpCountryResolver
import com.example.domain.model.ConfigSource
import com.example.domain.model.SourceType
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class SubscriptionAndOrchestratorTest {

    @Test
    fun `SubscriptionCollector normalizes GitHub blob URLs and parses Base64 subscription with userinfo`() = runTest {
        val rawGitHubUrl = SubscriptionCollector.normalizeUrl(
            "https://github.com/owner/repo/blob/main/sub.txt",
            SourceType.RAW_URL
        )
        assertEquals("https://raw.githubusercontent.com/owner/repo/main/sub.txt", rawGitHubUrl)

        val subBody = Base64.getEncoder().encodeToString(
            """
            vless://11111111-1111-1111-1111-111111111111@s1.example.com:443?security=tls#NodeOne
            trojan://pass123@s2.example.com:443#NodeTwo
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        )

        val fetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                return HttpFetchResult.Success(
                    HttpFetchResponse(
                        statusCode = 200,
                        headers = mapOf("subscription-userinfo" to "upload=1024; download=2048; total=10240; expire=1800000000"),
                        body = subBody,
                        finalUrl = url
                    )
                )
            }
        }

        val collector = SubscriptionCollector(fetcher)
        val result = collector.collect(
            ConfigSource(
                id = 3L,
                name = "GitHub Sub",
                type = SourceType.RAW_URL,
                location = "https://github.com/owner/repo/blob/main/sub.txt"
            )
        )

        assertNull(result.error)
        assertEquals(2, result.configs.size)
        assertNotNull(result.subscriptionInfo)
        assertEquals(1024L, result.subscriptionInfo?.uploadBytes)
        assertEquals(2048L, result.subscriptionInfo?.downloadBytes)
        assertEquals(10240L, result.subscriptionInfo?.totalBytes)
        assertEquals(1800000000L, result.subscriptionInfo?.expireEpochSeconds)
    }

    @Test
    fun `SourceRepository deduplicates normalized locations and updates settings`() = runTest {
        val dao = InMemorySourceDao()
        val repo = SourceRepository(dao)

        val first = repo.addTelegramSource("@TestChan", displayName = "Test Channel", maxPages = 5, recentLimit = 80)
        assertTrue(first.isSuccess)
        assertEquals("https://t.me/s/testchan", first.getOrThrow().location)

        val dup = repo.addTelegramSource("https://t.me/s/TESTCHAN")
        assertTrue(dup.isFailure)
        assertTrue(dup.exceptionOrNull() is SourceRepository.DuplicateSourceException)

        val invalid = repo.addUrlSource("ftp://bad-scheme.example.com", SourceType.SUBSCRIPTION_URL)
        assertTrue(invalid.isFailure)

        val id = first.getOrThrow().id
        assertTrue(repo.updateTelegramSettings(id, "Renamed", maxPages = 99, recentLimit = 200))
        val updated = repo.getById(id)!!
        assertEquals("Renamed", updated.name)
        assertEquals(20, updated.telegramMaxPages) // clamped to MAX_ALLOWED_PAGES
        assertEquals(200, updated.telegramRecentLimit)
    }

    @Test
    fun `CollectionOrchestrator deduplicates across sources enriches countries and records stats`() = runTest {
        val sourceDao = InMemorySourceDao()
        val configDao = InMemoryConfigDao()
        val sourceRepo = SourceRepository(sourceDao)
        val proxyRepo = ProxyRepository(configDao, sourceDao, NoOpTestResultDao(), InMemoryTombstoneDao())

        val s1 = sourceRepo.addTelegramSource("@chan_one").getOrThrow().id
        val s2 = sourceRepo.addUrlSource("https://sub.example.com/list.txt", SourceType.SUBSCRIPTION_URL).getOrThrow().id

        val sharedUri = "vless://11111111-1111-1111-1111-111111111111@de.server.com:443?security=tls#NoFlagNode"
        val uniqueUri = "trojan://pass@fi.server.com:443#🇫🇮%20Finland"

        val fetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                return when {
                    url.startsWith("https://t.me/s/chan_one") -> HttpFetchResult.Success(
                        HttpFetchResponse(
                            200,
                            emptyMap(),
                            """<div class="tgme_widget_message" data-post="chan_one/1"><div class="tgme_widget_message_text">$sharedUri</div></div>""",
                            url
                        )
                    )
                    url == "https://sub.example.com/list.txt" -> HttpFetchResult.Success(
                        HttpFetchResponse(200, emptyMap(), "$sharedUri\n$uniqueUri", url)
                    )
                    else -> HttpFetchResult.Failure(CollectionError.HttpStatus(404))
                }
            }
        }

        val resolver = object : IpCountryResolver {
            override suspend fun resolveCountryCode(serverHostOrIp: String): String? =
                if (serverHostOrIp == "de.server.com") "DE" else null
        }

        val orchestrator = CollectionOrchestrator(
            sourceRepository = sourceRepo,
            proxyRepository = proxyRepo,
            telegramCollector = TelegramChannelCollector(fetcher),
            subscriptionCollector = SubscriptionCollector(fetcher),
            ipCountryResolver = resolver
        )

        val emissions = orchestrator.collectAllEnabledFlow(concurrencyLimit = 1).toList()
        val completed = emissions.last() as CollectionProgress.Completed
        assertEquals(2, completed.report.succeededSources)
        assertEquals(0, completed.report.failedSources)
        assertEquals(2, completed.report.totalNewlyAdded)
        // One of the two occurrences of sharedUri is counted as a DB duplicate
        assertEquals(1, completed.report.totalDuplicates)

        val saved = configDao.all()
        assertEquals(2, saved.size)
        val deConfig = saved.first { it.server == "de.server.com" }
        assertEquals("DE", deConfig.countryCode)
        assertEquals("🇩🇪", deConfig.countryFlag)

        val updatedSource1 = sourceRepo.getById(s1)!!
        val updatedSource2 = sourceRepo.getById(s2)!!
        assertEquals(1, updatedSource1.lastFoundCount)
        assertEquals(2, updatedSource2.lastFoundCount)
        assertNull(updatedSource1.lastError)
        assertNull(updatedSource2.lastError)
    }

    @Test
    fun `SubscriptionCollector returns CleartextHttpNotAllowed for external http URLs`() = runTest {
        var fetchCalled = false
        val fetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                fetchCalled = true
                return HttpFetchResult.Failure(CollectionError.NetworkTimeout)
            }
        }
        val collector = SubscriptionCollector(fetcher)
        val result = collector.collect(
            ConfigSource(
                id = 10L,
                name = "Insecure Sub",
                type = SourceType.SUBSCRIPTION_URL,
                location = "http://example.com/sub.txt"
            )
        )
        assertEquals(CollectionError.CleartextHttpNotAllowed, result.error)
        assertEquals(false, fetchCalled)
    }

    @Test
    fun `RedirectLimitInterceptor enforces max 5 redirects and blocks cleartext downgrade`() {
        val hops = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(RedirectLimitInterceptor(maxRedirects = 5))
            .addInterceptor { chain ->
                val hop = hops.incrementAndGet()
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://example.com/hop$hop")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        var thrown: Throwable? = null
        try {
            client.newCall(Request.Builder().url("https://example.com/start").build()).execute()
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is TooManyRedirectsException)
        assertEquals(6, hops.get()) // initial + 5 redirects before rejecting 6th hop

        val downgradeClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(RedirectLimitInterceptor(maxRedirects = 5))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "http://insecure.example.com/sub.txt")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        var downgradeError: Throwable? = null
        try {
            downgradeClient.newCall(Request.Builder().url("https://example.com/start").build()).execute()
        } catch (t: Throwable) {
            downgradeError = t
        }
        assertTrue(downgradeError is CleartextRedirectBlockedException)
    }

    private class InMemorySourceDao : ConfigSourceDao {
        private var nextId = 1L
        private val items = mutableListOf<ConfigSourceEntity>()
        private val flow = MutableStateFlow<List<ConfigSourceEntity>>(emptyList())

        override fun observeAllSources(): Flow<List<ConfigSourceEntity>> = flow
        override suspend fun getEnabledSources(): List<ConfigSourceEntity> = items.filter { it.isEnabled }
        override suspend fun getAllSources(): List<ConfigSourceEntity> = items.toList()
        override suspend fun getById(id: Long): ConfigSourceEntity? = items.firstOrNull { it.id == id }
        override suspend fun getByLocation(location: String): ConfigSourceEntity? = items.firstOrNull { it.location == location }

        override suspend fun insertIgnore(source: ConfigSourceEntity): Long {
            if (items.any { it.location == source.location }) return -1L
            val inserted = source.copy(id = nextId++)
            items.add(inserted)
            flow.value = items.toList()
            return inserted.id
        }

        override suspend fun update(source: ConfigSourceEntity) {
            val idx = items.indexOfFirst { it.id == source.id }
            if (idx >= 0) {
                items[idx] = source
                flow.value = items.toList()
            }
        }

        override suspend fun setEnabled(id: Long, enabled: Boolean) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                items[idx] = items[idx].copy(isEnabled = enabled)
                flow.value = items.toList()
            }
        }

        override suspend fun updateSourceStats(id: Long, lastUpdatedAtMs: Long, lastFoundCount: Int, lastError: String?) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                items[idx] = items[idx].copy(
                    lastUpdatedAtMs = lastUpdatedAtMs,
                    lastFoundCount = lastFoundCount,
                    lastError = lastError
                )
                flow.value = items.toList()
            }
        }

        override suspend fun updateSourceDetails(
            id: Long,
            name: String,
            location: String,
            telegramMaxPages: Int,
            telegramRecentLimit: Int
        ) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                items[idx] = items[idx].copy(
                    name = name,
                    location = location,
                    telegramMaxPages = telegramMaxPages,
                    telegramRecentLimit = telegramRecentLimit
                )
                flow.value = items.toList()
            }
        }

        override suspend fun markBuiltInMetadata(location: String, isBuiltIn: Boolean, builtInGroup: String?) {
            items.forEachIndexed { idx, item ->
                if (item.location == location) {
                    items[idx] = item.copy(isBuiltIn = isBuiltIn, builtInGroup = builtInGroup)
                }
            }
            flow.value = items.toList()
        }

        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            flow.value = items.toList()
        }
    }

    private class InMemoryConfigDao : ProxyConfigDao {
        private var nextId = 1L
        private val items = mutableListOf<ProxyConfigEntity>()

        fun all(): List<ProxyConfigEntity> = items.toList()

        override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
        override suspend fun getById(id: Long): ProxyConfigEntity? = items.firstOrNull { it.id == id }
        override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> = items.filter { it.isEnabled }
        override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> = items.filter { it.id in ids }
        override suspend fun getAllNormalizedHashes(): List<String> = items.map { it.normalizedHash }
        override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> = items.filter { it.isEnabled && it.lastTestedAtMs == null }

        override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> =
            configs.map { insertIgnoreSingle(it) }

        override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long {
            if (items.any { it.normalizedHash == config.normalizedHash }) return -1L
            val saved = config.copy(id = nextId++)
            items.add(saved)
            return saved.id
        }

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
        override suspend fun deleteByIds(ids: List<Long>) {
            items.removeAll { it.id in ids }
        }
        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> =
            items.filter { it.id in testedIds && it.consecutiveFailures >= threshold && !it.isFavorite }
        override suspend fun deleteStaleUnfavorited(threshold: Int): Int = 0
    }

    private class NoOpTestResultDao : TestResultDao {
        override fun observeHistoryForConfig(configId: Long, limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
        override suspend fun getRecentHistoryForConfig(configId: Long, limit: Int): List<TestResultEntity> = emptyList()
        override suspend fun insert(result: TestResultEntity): Long = 0L
        override fun observeRecentResults(limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
        override suspend fun deleteAll(): Int = 0
        override suspend fun trimHistoryForConfig(configId: Long, keepCount: Int) {}
    }
}

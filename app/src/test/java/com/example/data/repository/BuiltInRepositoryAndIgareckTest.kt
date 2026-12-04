package com.example.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.example.data.collector.HttpFetchResponse
import com.example.data.collector.HttpFetchResult
import com.example.data.collector.HttpFetcher
import com.example.data.collector.SubscriptionCollector
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.domain.collector.CollectionError
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.SourceType
import com.example.domain.model.TransportType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BuiltInRepositoryAndIgareckTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createTestPrefsRepo(testScope: TestScope): UserPreferencesRepository {
        val file = File(tempFolder.newFolder(), "test_prefs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { file }
        )
        return UserPreferencesRepository(
            dataStore = dataStore,
            deviceDefaultConcurrency = 6
        )
    }

    @Test
    fun `builtInDefinitions registers all 3 Igareck BLACK LIST feeds and zero WHITE LIST feeds`() {
        val defs = SourceRepository.builtInDefinitions()
        val igareckFeeds = defs.filter { it.builtInGroup == SourceRepository.GROUP_IGARECK }
        assertEquals(3, igareckFeeds.size)

        val mobile = igareckFeeds.first { it.location.endsWith("BLACK_VLESS_RUS_mobile.txt") }
        val full = igareckFeeds.first { it.location.endsWith("BLACK_VLESS_RUS.txt") }
        val ssAll = igareckFeeds.first { it.location.endsWith("BLACK_SS%2BAll_RUS.txt") }

        assertTrue(mobile.isEnabled)
        assertFalse(full.isEnabled)
        assertFalse(ssAll.isEnabled)
        assertTrue(defs.none { it.location.contains("WHITE", ignoreCase = true) })
    }

    @Test
    fun `initializeBuiltInSources upgrades legacy installs with Igareck while preserving user sources`() = runTest(UnconfinedTestDispatcher()) {
        val prefs = createTestPrefsRepo(this)
        val dao = InMemorySourceDao()

        // Simulate legacy install that already seeded TGProto + Barry-far + added a custom source
        val legacyFeeds = SourceRepository.builtInDefinitions().filter {
            it.builtInGroup == SourceRepository.GROUP_TGPROTO || it.builtInGroup == SourceRepository.GROUP_BARRYFAR
        }
        legacyFeeds.forEach { feed ->
            val modified = if (feed.location.endsWith("Sub2.txt")) feed.copy(isEnabled = false) else feed
            dao.insertIgnore(modified.toEntity())
        }
        dao.insertIgnore(
            ConfigSource(
                name = "My Custom Sub",
                type = SourceType.SUBSCRIPTION_URL,
                location = "https://custom.example.com/sub.txt",
                isEnabled = true
            ).toEntity()
        )
        // Legacy DataStore state: builtInSourcesSeeded = true, seededBuiltInGroups missing
        prefs.setBuiltInSourcesSeeded(true)

        val sourceRepo = SourceRepository(dao, prefs)
        sourceRepo.initializeBuiltInSources()

        val allSources = dao.getAllSources()
        // All 3 Igareck feeds added
        assertEquals(3, allSources.count { it.builtInGroup == SourceRepository.GROUP_IGARECK })
        // Custom user source preserved
        assertTrue(allSources.any { it.location == "https://custom.example.com/sub.txt" })
        // User's disabled state on Sub2 preserved
        assertFalse(allSources.first { it.location.endsWith("Sub2.txt") }.isEnabled)
        // Groups now marked seeded in DataStore
        assertTrue(prefs.getCurrentSettings().seededBuiltInGroups.contains(SourceRepository.GROUP_IGARECK))
    }

    @Test
    fun `BuiltInRepositoryRegistry filters sources and configs according to user repository selection`() {
        val tgSource = ConfigSource(
            id = 1L,
            name = "TGProto",
            type = SourceType.RAW_URL,
            location = "https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies.txt",
            isEnabled = true,
            isBuiltIn = true,
            builtInGroup = SourceRepository.GROUP_TGPROTO
        )
        val barrySource = ConfigSource(
            id = 2L,
            name = "Barry-far Sub 1",
            type = SourceType.SUBSCRIPTION_URL,
            location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub1.txt",
            isEnabled = true,
            isBuiltIn = true,
            builtInGroup = SourceRepository.GROUP_BARRYFAR
        )
        val igareckSource = ConfigSource(
            id = 3L,
            name = "Igareck - BLACK VLESS Mobile",
            type = SourceType.RAW_URL,
            location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
            isEnabled = true,
            isBuiltIn = true,
            builtInGroup = SourceRepository.GROUP_IGARECK
        )
        val customSource = ConfigSource(
            id = 4L,
            name = "Custom Channel",
            type = SourceType.TELEGRAM_CHANNEL,
            location = "https://t.me/s/mycustom",
            isEnabled = true,
            isBuiltIn = false
        )

        fun cfg(id: Long, sourceId: Long?) = ProxyConfig(
            id = id,
            normalizedHash = "hash-$id",
            protocol = ProxyProtocol.VLESS,
            server = "s$id.example.com",
            port = 443,
            credential = "uuid-$id",
            transport = TransportType.TCP,
            security = SecurityType.TLS,
            remark = "Node $id",
            rawUri = "vless://uuid-$id@s$id.example.com:443#Node$id",
            sourceId = sourceId
        )

        val allSources = listOf(tgSource, barrySource, igareckSource, customSource)
        val allConfigs = listOf(cfg(1, 1L), cfg(2, 2L), cfg(3, 3L), cfg(4, 4L), cfg(5, null))

        // Only Igareck selected: Barry-far and TGProto built-ins excluded, Igareck + Custom + Manual preserved
        val igareckOnly = UserSettings(
            useAllRepositories = false,
            selectedBuiltInRepos = setOf(BuiltInRepoId.IGARECK.key)
        )
        assertFalse(BuiltInRepositoryRegistry.isSourceEligibleForSync(tgSource, igareckOnly))
        assertFalse(BuiltInRepositoryRegistry.isSourceEligibleForSync(barrySource, igareckOnly))
        assertTrue(BuiltInRepositoryRegistry.isSourceEligibleForSync(igareckSource, igareckOnly))
        assertTrue(BuiltInRepositoryRegistry.isSourceEligibleForSync(customSource, igareckOnly))

        val filteredIds = BuiltInRepositoryRegistry.filterEligibleConfigs(allConfigs, allSources, igareckOnly).map { it.id }
        assertEquals(listOf(3L, 4L, 5L), filteredIds)

        // All repositories enabled: everything enabled is included
        val allEnabledSettings = UserSettings(useAllRepositories = true)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), BuiltInRepositoryRegistry.filterEligibleConfigs(allConfigs, allSources, allEnabledSettings).map { it.id })
    }

    @Test
    fun `UserPreferencesRepository persists repository selection and normalized GitHub mirror URL`() = runTest(UnconfinedTestDispatcher()) {
        val prefs = createTestPrefsRepo(this)

        prefs.setUseAllRepositories(false)
        prefs.setBuiltInRepositorySelected(BuiltInRepoId.BARRYFAR.key, false)
        assertTrue(prefs.setGithubMirrorBaseUrl("https://ghproxy.example.com/"))
        assertFalse(prefs.setGithubMirrorBaseUrl("http://insecure.example.com/mirror"))

        val updated = prefs.getCurrentSettings()
        assertFalse(updated.useAllRepositories)
        assertEquals(setOf("igareck", "tgproto"), updated.selectedBuiltInRepos)
        assertEquals("https://ghproxy.example.com", updated.githubMirrorBaseUrl)
    }

    @Test
    fun `SubscriptionCollector falls back from raw githubusercontent to jsDelivr and custom GitHub mirror`() = runTest(UnconfinedTestDispatcher()) {
        val prefs = createTestPrefsRepo(this)
        prefs.setGithubMirrorBaseUrl("https://mirror.example.com")

        val requestedUrls = mutableListOf<String>()
        val validPayload = "vless://11111111-1111-1111-1111-111111111111@vpn.example.com:443?security=tls#IgareckNode"

        // Case 1: raw fails -> jsDelivr succeeds cleanly with refs/heads/ stripped
        val jsdelivrFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                requestedUrls.add(url)
                return if (url.startsWith("https://cdn.jsdelivr.net/")) {
                    HttpFetchResult.Success(HttpFetchResponse(200, emptyMap(), validPayload, url))
                } else {
                    HttpFetchResult.Failure(CollectionError.NetworkTimeout)
                }
            }
        }
        val source = ConfigSource(
            id = 20L,
            name = "Igareck - BLACK VLESS Mobile",
            type = SourceType.RAW_URL,
            location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt"
        )
        val collector1 = SubscriptionCollector(jsdelivrFetcher, prefs)
        val result1 = collector1.collect(source)
        assertNull(result1.error)
        assertEquals(1, result1.configs.size)
        assertEquals(
            listOf(
                "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
                "https://cdn.jsdelivr.net/gh/igareck/vpn-configs-for-russia@main/BLACK_VLESS_RUS_mobile.txt"
            ),
            requestedUrls
        )

        // Case 2: raw and jsDelivr fail -> custom mirror succeeds
        requestedUrls.clear()
        val mirrorFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                requestedUrls.add(url)
                return if (url.startsWith("https://mirror.example.com/")) {
                    HttpFetchResult.Success(HttpFetchResponse(200, emptyMap(), validPayload, url))
                } else {
                    HttpFetchResult.Failure(CollectionError.NetworkTimeout)
                }
            }
        }
        val collector2 = SubscriptionCollector(mirrorFetcher, prefs)
        val result2 = collector2.collect(source)
        assertNull(result2.error)
        assertEquals(1, result2.configs.size)
        assertEquals(
            "https://mirror.example.com/https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
            requestedUrls.last()
        )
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
        ) {}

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
}

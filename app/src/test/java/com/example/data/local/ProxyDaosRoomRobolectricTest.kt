package com.example.data.local

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.SourceType
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ProxyDaosRoomRobolectricTest {

    private lateinit var db: ProxyPulseDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ProxyPulseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `getUntestedEnabled returns only enabled untested configs ordered newest first`() = runTest {
        val dao = db.proxyConfigDao()
        val idOlderUntested = dao.insertIgnoreSingle(
            sampleEntity(hash = "h1", remark = "Older Untested", isEnabled = true, lastTestedAtMs = null, discoveredAtMs = 100L)
        )
        val idNewerUntested = dao.insertIgnoreSingle(
            sampleEntity(hash = "h2", remark = "Newer Untested", isEnabled = true, lastTestedAtMs = null, discoveredAtMs = 300L)
        )
        dao.insertIgnoreSingle(
            sampleEntity(hash = "h3", remark = "Disabled Untested", isEnabled = false, lastTestedAtMs = null, discoveredAtMs = 400L)
        )
        dao.insertIgnoreSingle(
            sampleEntity(hash = "h4", remark = "Already Tested", isEnabled = true, lastTestedAtMs = 999L, discoveredAtMs = 500L)
        )

        val result = dao.getUntestedEnabled()
        assertEquals(listOf(idNewerUntested, idOlderUntested), result.map { it.id })
    }

    @Test
    fun `updateTestMetricsExtended and updateHostCountry persist real Room columns cleanly`() = runTest {
        val dao = db.proxyConfigDao()
        val id = dao.insertIgnoreSingle(
            sampleEntity(hash = "h_ext", remark = "Extended Target", isEnabled = true, lastTestedAtMs = null, discoveredAtMs = 100L)
        )

        dao.updateTestMetricsExtended(
            id = id,
            lastTestedAtMs = 2_000L,
            lastLatencyMs = 68,
            lastDownloadSpeedMbps = 54.5,
            lastUploadSpeedMbps = 21.2,
            packetLossPercent = 0.0,
            verificationStatus = VerificationStatus.FULLY_TESTED,
            consecutiveFailures = 0,
            lastCountedFailureAtMs = null,
            healthScore = 95
        )
        dao.updateHostCountry(id = id, hostCountryCode = "DE", hostCountryFlag = "🇩🇪")

        val updated = dao.getById(id)
        assertNotNull(updated)
        updated!!
        assertEquals(2_000L, updated.lastTestedAtMs)
        assertEquals(68, updated.lastLatencyMs)
        assertEquals(54.5, updated.lastDownloadSpeedMbps!!, 0.01)
        assertEquals(21.2, updated.lastUploadSpeedMbps!!, 0.01)
        assertEquals(0.0, updated.packetLossPercent!!, 0.01)
        assertEquals(VerificationStatus.FULLY_TESTED, updated.verificationStatus)
        assertEquals(95, updated.healthScore)
        assertEquals("DE", updated.hostCountryCode)
        assertEquals("🇩🇪", updated.hostCountryFlag)
        assertEquals("DE", updated.countryCode)
        assertEquals("🇩🇪", updated.countryFlag)

        // Ensure second call with null speed preserves existing download/upload speed via COALESCE
        dao.updateTestMetricsExtended(
            id = id,
            lastTestedAtMs = 3_000L,
            lastLatencyMs = 74,
            lastDownloadSpeedMbps = null,
            lastUploadSpeedMbps = null,
            packetLossPercent = 5.0,
            verificationStatus = VerificationStatus.PROTOCOL_VALID,
            consecutiveFailures = 0,
            lastCountedFailureAtMs = null,
            healthScore = 88
        )
        val afterSecond = dao.getById(id)!!
        assertEquals(54.5, afterSecond.lastDownloadSpeedMbps!!, 0.01)
        assertEquals(21.2, afterSecond.lastUploadSpeedMbps!!, 0.01)
        assertEquals(VerificationStatus.PROTOCOL_VALID, afterSecond.verificationStatus)
    }

    @Test
    fun `getAllSources and markBuiltInMetadata operate against real SQLite table`() = runTest {
        val dao = db.configSourceDao()
        val id1 = dao.insertIgnore(
            ConfigSourceEntity(
                name = "Feed 1",
                type = SourceType.RAW_URL,
                location = "https://example.com/feed1.txt",
                isEnabled = true,
                createdAtMs = 100L
            )
        )
        val id2 = dao.insertIgnore(
            ConfigSourceEntity(
                name = "Feed 2",
                type = SourceType.RAW_URL,
                location = "https://example.com/feed2.txt",
                isEnabled = false,
                createdAtMs = 200L
            )
        )
        assertTrue(id1 > 0 && id2 > 0)

        dao.markBuiltInMetadata(
            location = "https://example.com/feed1.txt",
            isBuiltIn = true,
            builtInGroup = "IGARECK"
        )

        val all = dao.getAllSources()
        assertEquals(listOf(id2, id1), all.map { it.id })
        val feed1 = all.first { it.id == id1 }
        val feed2 = all.first { it.id == id2 }
        assertTrue(feed1.isBuiltIn)
        assertEquals("IGARECK", feed1.builtInGroup)
        assertEquals(false, feed2.isBuiltIn)
        assertNull(feed2.builtInGroup)
    }

    private fun sampleEntity(
        hash: String,
        remark: String,
        isEnabled: Boolean,
        lastTestedAtMs: Long?,
        discoveredAtMs: Long
    ) = ProxyConfigEntity(
        normalizedHash = hash,
        protocol = ProxyProtocol.VLESS,
        server = "example.net",
        port = 443,
        credential = "uuid",
        transport = "tcp",
        security = SecurityType.TLS,
        remark = remark,
        rawUri = "vless://uuid@example.net:443#$hash",
        isEnabled = isEnabled,
        lastTestedAtMs = lastTestedAtMs,
        discoveredAtMs = discoveredAtMs
    )
}

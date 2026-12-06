package com.example.data.local

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteTransactionListener
import android.os.CancellationSignal
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.SourceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class Phase7DatabaseMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `migration 3 to 4 preserves user configs, sources, history, tombstones and matches 4json schema`() {
        val dbFile = File(tempFolder.root, "migration_v3_v4.db")
        val db = SqliteCliDatabase(dbFile)

        val v3Statements = listOf(
            """
            CREATE TABLE IF NOT EXISTS `proxy_configs` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `normalizedHash` TEXT NOT NULL,
                `protocol` TEXT NOT NULL,
                `server` TEXT NOT NULL,
                `port` INTEGER NOT NULL,
                `credential` TEXT NOT NULL,
                `method` TEXT,
                `transport` TEXT NOT NULL,
                `security` TEXT NOT NULL,
                `sni` TEXT,
                `host` TEXT,
                `path` TEXT,
                `serviceName` TEXT,
                `fingerprint` TEXT,
                `publicKey` TEXT,
                `shortId` TEXT,
                `spiderX` TEXT,
                `flow` TEXT,
                `alpn` TEXT NOT NULL,
                `allowInsecure` INTEGER NOT NULL,
                `encryption` TEXT,
                `headerType` TEXT,
                `alterId` INTEGER NOT NULL,
                `obfs` TEXT,
                `obfsPassword` TEXT,
                `upMbps` INTEGER,
                `downMbps` INTEGER,
                `congestionControl` TEXT,
                `udpRelayMode` TEXT,
                `remark` TEXT NOT NULL,
                `countryCode` TEXT,
                `countryFlag` TEXT,
                `sourceId` INTEGER,
                `sourceName` TEXT NOT NULL,
                `rawUri` TEXT NOT NULL,
                `discoveredAtMs` INTEGER NOT NULL,
                `lastTestedAtMs` INTEGER,
                `lastLatencyMs` INTEGER,
                `lastDownloadSpeedMbps` REAL,
                `consecutiveFailures` INTEGER NOT NULL,
                `lastCountedFailureAtMs` INTEGER,
                `healthScore` INTEGER NOT NULL,
                `isFavorite` INTEGER NOT NULL,
                `isEnabled` INTEGER NOT NULL,
                `riskLevel` TEXT NOT NULL,
                `extraParams` TEXT NOT NULL
            )
            """.trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_proxy_configs_normalizedHash` ON `proxy_configs` (`normalizedHash`)",
            "CREATE INDEX IF NOT EXISTS `index_proxy_configs_healthScore` ON `proxy_configs` (`healthScore`)",
            "CREATE INDEX IF NOT EXISTS `index_proxy_configs_sourceId` ON `proxy_configs` (`sourceId`)",
            """
            CREATE TABLE IF NOT EXISTS `config_sources` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `name` TEXT NOT NULL,
                `type` TEXT NOT NULL,
                `location` TEXT NOT NULL,
                `isEnabled` INTEGER NOT NULL,
                `telegramMaxPages` INTEGER NOT NULL,
                `telegramRecentLimit` INTEGER NOT NULL,
                `lastUpdatedAtMs` INTEGER,
                `lastFoundCount` INTEGER NOT NULL,
                `lastError` TEXT,
                `createdAtMs` INTEGER NOT NULL
            )
            """.trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_config_sources_location` ON `config_sources` (`location`)",
            """
            CREATE TABLE IF NOT EXISTS `test_results` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `configId` INTEGER NOT NULL,
                `testedAtMs` INTEGER NOT NULL,
                `stage` TEXT NOT NULL,
                `success` INTEGER NOT NULL,
                `outcome` TEXT NOT NULL,
                `baselinePassed` INTEGER NOT NULL,
                `latencyMs` INTEGER,
                `downloadSpeedMbps` REAL,
                `errorCode` TEXT,
                FOREIGN KEY(`configId`) REFERENCES `proxy_configs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_test_results_configId_testedAtMs` ON `test_results` (`configId`, `testedAtMs`)",
            """
            CREATE TABLE IF NOT EXISTS `removed_config_tombstones` (
                `normalizedHash` TEXT NOT NULL,
                `removedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`normalizedHash`)
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_removed_config_tombstones_removedAtMs` ON `removed_config_tombstones` (`removedAtMs`)"
        )
        v3Statements.forEach { db.execSQL(it) }

        // Seed existing user source + manual tested config + untested config + history + tombstone
        db.execSQL(
            """
            INSERT INTO `config_sources` (`id`, `name`, `type`, `location`, `isEnabled`, `telegramMaxPages`, `telegramRecentLimit`, `lastFoundCount`, `createdAtMs`)
            VALUES (1, 'My Custom Channel', 'TELEGRAM_CHANNEL', 'https://t.me/s/mycustom', 1, 3, 60, 12, 1700000000000)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO `proxy_configs` (
                `id`, `normalizedHash`, `protocol`, `server`, `port`, `credential`, `transport`, `security`,
                `alpn`, `allowInsecure`, `alterId`, `remark`, `countryCode`, `countryFlag`, `sourceId`, `sourceName`,
                `rawUri`, `discoveredAtMs`, `lastTestedAtMs`, `lastLatencyMs`, `lastDownloadSpeedMbps`,
                `consecutiveFailures`, `healthScore`, `isFavorite`, `isEnabled`, `riskLevel`, `extraParams`
            ) VALUES (
                1, 'user_tested_hash', 'VLESS', 'de.user.example', 443, 'u1', 'tcp', 'TLS',
                '[]', 0, 0, 'User Tested', 'DE', '🇩🇪', 1, 'My Custom Channel',
                'vless://u1@de.user.example:443#User', 1700000000000, 1700000100000, 88, 24.5,
                0, 91, 1, 1, 'PUBLIC_TLS_WARNING', '{}'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO `proxy_configs` (
                `id`, `normalizedHash`, `protocol`, `server`, `port`, `credential`, `transport`, `security`,
                `alpn`, `allowInsecure`, `alterId`, `remark`, `sourceName`, `rawUri`, `discoveredAtMs`,
                `consecutiveFailures`, `healthScore`, `isFavorite`, `isEnabled`, `riskLevel`, `extraParams`
            ) VALUES (
                2, 'user_untested_hash', 'TROJAN', 'nl.user.example', 443, 'p2', 'tcp', 'TLS',
                '[]', 0, 0, 'User Untested', 'Manual Import', 'trojan://p2@nl.user.example:443#Untested', 1700000000000,
                0, 0, 0, 1, 'PUBLIC_TLS_WARNING', '{}'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO `test_results` (`id`, `configId`, `testedAtMs`, `stage`, `success`, `outcome`, `baselinePassed`, `latencyMs`)
            VALUES (1, 1, 1700000100000, 'STAGE2_REAL_HTTP', 1, 'SUCCESS', 1, 88)
            """.trimIndent()
        )
        db.execSQL(
            "INSERT INTO `removed_config_tombstones` (`normalizedHash`, `removedAtMs`) VALUES ('dead_hash', 1700000000000)"
        )

        DatabaseMigrations.MIGRATION_3_4.migrate(db)

        // Verify all existing records survived intact with backfilled v4 metadata
        db.query("SELECT remark, verificationStatus, hostCountryCode, hostCountryFlag FROM proxy_configs WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("User Tested", c.getString(0))
            assertEquals("FULLY_TESTED", c.getString(1))
            assertEquals("DE", c.getString(2))
            assertEquals("🇩🇪", c.getString(3))
        }
        db.query("SELECT remark, verificationStatus FROM proxy_configs WHERE id = 2").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("User Untested", c.getString(0))
            assertEquals("UNTESTED", c.getString(1))
        }
        db.query("SELECT name, isBuiltIn FROM config_sources WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("My Custom Channel", c.getString(0))
            assertEquals(0, c.getInt(1))
        }
        db.query("SELECT COUNT(*) FROM test_results WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM removed_config_tombstones WHERE normalizedHash = 'dead_hash'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }

        // Verify exact schema parity with exported 4.json
        val schema4File = resolveSchemaFile("4.json")
        val schema4Root = Json.parseToJsonElement(schema4File.readText()).jsonObject
        val entities = schema4Root["database"]!!.jsonObject["entities"]!!.jsonArray

        for (entityEl in entities) {
            val entityObj = entityEl.jsonObject
            val tableName = entityObj["tableName"]!!.jsonPrimitive.content
            val expectedCols = entityObj["fields"]!!.jsonArray.associate { f ->
                val colName = f.jsonObject["columnName"]!!.jsonPrimitive.content
                val notNull = f.jsonObject["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
                colName to notNull
            }

            val actualCols = linkedMapOf<String, Boolean>()
            db.query("PRAGMA table_info(`$tableName`)").use { c ->
                while (c.moveToNext()) {
                    actualCols[c.getString(1)] = c.getInt(3) == 1
                }
            }
            assertEquals("Columns mismatch for $tableName", expectedCols, actualCols)

            val expectedIndices = entityObj["indices"]!!.jsonArray.map {
                it.jsonObject["name"]!!.jsonPrimitive.content
            }.toSet()
            val actualIndices = mutableSetOf<String>()
            db.query("PRAGMA index_list(`$tableName`)").use { c ->
                while (c.moveToNext()) {
                    val idxName = c.getString(1)
                    if (!idxName.startsWith("sqlite_autoindex_")) {
                        actualIndices.add(idxName)
                    }
                }
            }
            assertEquals("Indices mismatch for $tableName", expectedIndices, actualIndices)
        }
    }

    @Test
    fun `built-in source seeding is idempotent, preserves user edits and deletions, and restores on request`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            tempFolder.newFile("seed_prefs.preferences_pb")
        }
        val prefs = UserPreferencesRepository(dataStore, 4)
        val dao = InMemoryConfigSourceDao()
        // Pre-existing user source
        dao.insertIgnore(
            ConfigSourceEntity(
                name = "User Feed",
                type = com.example.domain.model.SourceType.RAW_URL,
                location = "https://example.com/user.txt",
                isEnabled = true,
                createdAtMs = 1L
            )
        )
        val repo = SourceRepository(dao, prefs)

        repo.initializeBuiltInSources()
        val afterFirstSeed = dao.all()
        assertEquals(1 + SourceRepository.builtInDefinitions().size, afterFirstSeed.size)
        assertNotNull(afterFirstSeed.firstOrNull { it.location == "https://example.com/user.txt" })

        // User disables a Sub1 and deletes Sub2
        val sub1 = afterFirstSeed.first { it.location.endsWith("/Sub1.txt") }
        val sub2 = afterFirstSeed.first { it.location.endsWith("/Sub2.txt") }
        dao.setEnabled(sub1.id, false)
        dao.deleteById(sub2.id)

        // Subsequent launch must NOT re-add deleted Sub2 or re-enable Sub1
        repo.initializeBuiltInSources(forceRestoreMissing = false)
        assertFalse(dao.all().first { it.id == sub1.id }.isEnabled)
        assertTrue(dao.all().none { it.location.endsWith("/Sub2.txt") })

        // Explicit restore defaults restores missing Sub2 without touching user source or Sub1 toggle
        repo.initializeBuiltInSources(forceRestoreMissing = true)
        assertNotNull(dao.all().firstOrNull { it.location.endsWith("/Sub2.txt") })
        assertFalse(dao.all().first { it.id == sub1.id }.isEnabled)
        assertNotNull(dao.all().firstOrNull { it.location == "https://example.com/user.txt" })
    }

    private fun resolveSchemaFile(fileName: String): File {
        val candidates = listOf(
            File("schemas/com.example.data.local.ProxyPulseDatabase/$fileName"),
            File("app/schemas/com.example.data.local.ProxyPulseDatabase/$fileName")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate Room schema $fileName")
    }

    private class InMemoryConfigSourceDao : ConfigSourceDao {
        private var nextId = 1L
        private val items = mutableListOf<ConfigSourceEntity>()
        private val flow = MutableStateFlow<List<ConfigSourceEntity>>(emptyList())

        fun all(): List<ConfigSourceEntity> = items.toList()
        private fun emit() { flow.value = items.toList() }

        override fun observeAllSources(): Flow<List<ConfigSourceEntity>> = flow
        override suspend fun getEnabledSources(): List<ConfigSourceEntity> = items.filter { it.isEnabled }
        override suspend fun getAllSources(): List<ConfigSourceEntity> = items.toList()
        override suspend fun getById(id: Long): ConfigSourceEntity? = items.firstOrNull { it.id == id }
        override suspend fun getByLocation(location: String): ConfigSourceEntity? =
            items.firstOrNull { it.location == location }

        override suspend fun insertIgnore(source: ConfigSourceEntity): Long {
            if (items.any { it.location == source.location }) return -1L
            val saved = source.copy(id = nextId++)
            items.add(saved)
            emit()
            return saved.id
        }

        override suspend fun update(source: ConfigSourceEntity) {
            val idx = items.indexOfFirst { it.id == source.id }
            if (idx >= 0) { items[idx] = source; emit() }
        }

        override suspend fun setEnabled(id: Long, enabled: Boolean) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) { items[idx] = items[idx].copy(isEnabled = enabled); emit() }
        }

        override suspend fun updateSourceStats(id: Long, lastUpdatedAtMs: Long, lastFoundCount: Int, lastError: String?) {}
        override suspend fun updateSourceDetails(id: Long, name: String, location: String, telegramMaxPages: Int, telegramRecentLimit: Int) {}
        override suspend fun markBuiltInMetadata(location: String, isBuiltIn: Boolean, builtInGroup: String?) {
            val idx = items.indexOfFirst { it.location == location }
            if (idx >= 0) {
                items[idx] = items[idx].copy(isBuiltIn = isBuiltIn, builtInGroup = builtInGroup)
                emit()
            }
        }
        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            emit()
        }
    }

    private class SqliteCliDatabase(private val dbFile: File) : SupportSQLiteDatabase {
        override var version: Int = 3
        override val maximumSize: Long get() = Long.MAX_VALUE
        override var pageSize: Long = 4096L
        override val isReadOnly: Boolean get() = false
        override val isOpen: Boolean get() = true
        override val path: String get() = dbFile.absolutePath
        override val isWriteAheadLoggingEnabled: Boolean get() = false
        override val isDatabaseIntegrityOk: Boolean get() = true
        override val isDbLockedByCurrentThread: Boolean get() = false
        override val attachedDbs: List<android.util.Pair<String, String>>? get() = null

        override fun execSQL(sql: String) { runPythonSqlite("exec", sql) }
        override fun execSQL(sql: String, bindArgs: Array<out Any?>) = throw UnsupportedOperationException()

        override fun query(query: String): Cursor {
            val rawJson = runPythonSqlite("query", query)
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val cols = root["columns"]!!.jsonArray.map { it.jsonPrimitive.content }.toTypedArray()
            val rows = root["rows"]!!.jsonArray.map { rowEl ->
                rowEl.jsonArray.map { cell ->
                    if (cell.toString() == "null") null else cell.jsonPrimitive.content
                }.toTypedArray()
            }
            return SimpleCursor(cols, rows)
        }

        override fun query(query: String, bindArgs: Array<out Any?>): Cursor = query(query)
        override fun query(query: SupportSQLiteQuery): Cursor = query(query.sql)
        override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = query(query.sql)

        private fun runPythonSqlite(mode: String, sql: String): String {
            val script = """
                import json, sqlite3, sys
                db_path, mode, sql = sys.argv[1], sys.argv[2], sys.argv[3]
                conn = sqlite3.connect(db_path)
                cur = conn.cursor()
                if mode == "exec":
                    cur.execute(sql)
                    conn.commit()
                    print("")
                else:
                    cur.execute(sql)
                    cols = [d[0] for d in (cur.description or [])]
                    rows = cur.fetchall()
                    print(json.dumps({"columns": cols, "rows": rows}))
                conn.close()
            """.trimIndent()
            val pb = ProcessBuilder("python3", "-c", script, dbFile.absolutePath, mode, sql)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            if (exit != 0) throw IllegalStateException("SQLite error: $out\nSQL: $sql")
            return out.trim()
        }

        override fun close() {}
        override fun compileStatement(sql: String): SupportSQLiteStatement = throw UnsupportedOperationException()
        override fun beginTransaction() {}
        override fun beginTransactionNonExclusive() {}
        override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) {}
        override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) {}
        override fun endTransaction() {}
        override fun setTransactionSuccessful() {}
        override fun inTransaction(): Boolean = false
        override fun yieldIfContendedSafely(): Boolean = false
        override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean = false
        override fun needUpgrade(newVersion: Int): Boolean = false
        override fun setLocale(locale: Locale) {}
        override fun setMaxSqlCacheSize(cacheSize: Int) {}
        override fun setForeignKeyConstraintsEnabled(enabled: Boolean) {}
        override fun enableWriteAheadLogging(): Boolean = false
        override fun disableWriteAheadLogging() {}
        override fun setMaximumSize(numBytes: Long): Long = Long.MAX_VALUE
        override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long = 0L
        override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int = 0
        override fun update(table: String, conflictAlgorithm: Int, values: ContentValues, whereClause: String?, whereArgs: Array<out Any?>?): Int = 0
    }

    private class SimpleCursor(
        private val cols: Array<String>,
        private val rows: List<Array<String?>>
    ) : Cursor {
        private var pos = -1
        private var closed = false
        override fun getCount(): Int = rows.size
        override fun getPosition(): Int = pos
        override fun move(offset: Int): Boolean = moveToPosition(pos + offset)
        override fun moveToPosition(position: Int): Boolean {
            if (position < 0 || position >= rows.size) {
                pos = if (position < 0) -1 else rows.size
                return false
            }
            pos = position
            return true
        }
        override fun moveToFirst(): Boolean = moveToPosition(0)
        override fun moveToLast(): Boolean = moveToPosition(rows.size - 1)
        override fun moveToNext(): Boolean = moveToPosition(pos + 1)
        override fun moveToPrevious(): Boolean = moveToPosition(pos - 1)
        override fun isFirst(): Boolean = pos == 0 && rows.isNotEmpty()
        override fun isLast(): Boolean = pos == rows.size - 1 && rows.isNotEmpty()
        override fun isBeforeFirst(): Boolean = pos < 0 || rows.isEmpty()
        override fun isAfterLast(): Boolean = pos >= rows.size || rows.isEmpty()
        override fun getColumnIndex(columnName: String?): Int = cols.indexOfFirst { it == columnName }
        override fun getColumnIndexOrThrow(columnName: String?): Int = getColumnIndex(columnName).also {
            if (it < 0) throw IllegalArgumentException("Missing column $columnName")
        }
        override fun getColumnName(columnIndex: Int): String = cols[columnIndex]
        override fun getColumnNames(): Array<String> = cols
        override fun getColumnCount(): Int = cols.size
        override fun getBlob(columnIndex: Int): ByteArray = rows[pos][columnIndex]?.toByteArray() ?: ByteArray(0)
        override fun getString(columnIndex: Int): String? = rows[pos][columnIndex]
        override fun copyStringToBuffer(columnIndex: Int, buffer: android.database.CharArrayBuffer?) {}
        override fun getShort(columnIndex: Int): Short = rows[pos][columnIndex]!!.toDouble().toInt().toShort()
        override fun getInt(columnIndex: Int): Int = rows[pos][columnIndex]!!.toDouble().toInt()
        override fun getLong(columnIndex: Int): Long = rows[pos][columnIndex]!!.toDouble().toLong()
        override fun getFloat(columnIndex: Int): Float = rows[pos][columnIndex]!!.toFloat()
        override fun getDouble(columnIndex: Int): Double = rows[pos][columnIndex]!!.toDouble()
        override fun getType(columnIndex: Int): Int = if (rows[pos][columnIndex] == null) Cursor.FIELD_TYPE_NULL else Cursor.FIELD_TYPE_STRING
        override fun isNull(columnIndex: Int): Boolean = rows[pos][columnIndex] == null
        @Suppress("OVERRIDE_DEPRECATION")
        override fun deactivate() {}
        @Suppress("OVERRIDE_DEPRECATION")
        override fun requery(): Boolean = true
        override fun close() { closed = true }
        override fun isClosed(): Boolean = closed
        override fun registerContentObserver(observer: android.database.ContentObserver?) {}
        override fun unregisterContentObserver(observer: android.database.ContentObserver?) {}
        override fun registerDataSetObserver(observer: android.database.DataSetObserver?) {}
        override fun unregisterDataSetObserver(observer: android.database.DataSetObserver?) {}
        override fun setNotificationUri(cr: android.content.ContentResolver?, uri: android.net.Uri?) {}
        override fun getNotificationUri(): android.net.Uri? = null
        override fun getWantsAllOnMoveCalls(): Boolean = false
        override fun setExtras(extras: android.os.Bundle?) {}
        override fun getExtras(): android.os.Bundle = android.os.Bundle.EMPTY
        override fun respond(extras: android.os.Bundle?): android.os.Bundle = android.os.Bundle.EMPTY
    }
}

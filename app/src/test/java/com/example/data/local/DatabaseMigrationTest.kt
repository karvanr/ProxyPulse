package com.example.data.local

import android.content.ContentValues
import android.database.AbstractCursor
import android.database.Cursor
import android.database.sqlite.SQLiteTransactionListener
import android.os.CancellationSignal
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class DatabaseMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `migrating from v1 through v2 to v3 preserves rows, backfills outcomes, and matches exported v3 schema`() {
        val dbFile = File(tempFolder.root, "migration_test.db")
        val db = PythonSqliteSupportDatabase(dbFile)

        // 1. Initialize exact v1 schema from app/schemas/.../1.json
        val v1SchemaStatements = listOf(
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
                `lastDownloadSpeedMbps` DOUBLE,
                `consecutiveFailures` INTEGER NOT NULL,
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
                `latencyMs` INTEGER,
                `downloadSpeedMbps` DOUBLE,
                `errorCode` TEXT,
                FOREIGN KEY(`configId`) REFERENCES `proxy_configs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_test_results_configId_testedAtMs` ON `test_results` (`configId`, `testedAtMs`)"
        )
        v1SchemaStatements.forEach { db.execSQL(it) }

        // 2. Seed sample v1 data
        db.execSQL(
            """
            INSERT INTO `proxy_configs` (
                `id`, `normalizedHash`, `protocol`, `server`, `port`, `credential`, `transport`, `security`,
                `alpn`, `allowInsecure`, `alterId`, `remark`, `sourceName`, `rawUri`, `discoveredAtMs`,
                `consecutiveFailures`, `healthScore`, `isFavorite`, `isEnabled`, `riskLevel`, `extraParams`
            ) VALUES (
                1, 'hash_v1', 'VLESS', 'v1.example.com', 443, 'uuid-1', 'tcp', 'TLS',
                '[]', 0, 0, 'Berlin V1', 'Channel1', 'vless://uuid-1@v1.example.com:443#Berlin', 1700000000000,
                2, 84, 1, 1, 'PUBLIC_TLS_WARNING', '{}'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO `test_results` (`id`, `configId`, `testedAtMs`, `stage`, `success`, `latencyMs`)
            VALUES (10, 1, 1700000001000, 'STAGE2_REAL_HTTP', 1, 95)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO `test_results` (`id`, `configId`, `testedAtMs`, `stage`, `success`, `errorCode`)
            VALUES (11, 1, 1700000002000, 'STAGE2_REAL_HTTP', 0, 'tcp_timeout')
            """.trimIndent()
        )

        // 3. Execute real Room Migration 1 -> 2 -> 3
        DatabaseMigrations.MIGRATION_1_2.migrate(db)
        DatabaseMigrations.MIGRATION_2_3.migrate(db)

        // 4. Verify migrated data & backfilled defaults
        db.query("SELECT remark, lastCountedFailureAtMs, healthScore FROM proxy_configs WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Berlin V1", c.getString(0))
            assertTrue(c.isNull(1))
            assertEquals(84, c.getInt(2))
        }

        db.query("SELECT id, outcome, baselinePassed FROM test_results ORDER BY id ASC").use { c ->
            assertEquals(2, c.count)
            assertTrue(c.moveToFirst())
            assertEquals(10L, c.getLong(0))
            assertEquals("SUCCESS", c.getString(1))
            assertEquals(1, c.getInt(2))

            assertTrue(c.moveToNext())
            assertEquals(11L, c.getLong(0))
            assertEquals("CONFIG_DEAD", c.getString(1))
            assertEquals(1, c.getInt(2))
        }

        // Verify tombstone table is operational
        db.execSQL(
            "INSERT INTO `removed_config_tombstones` (`normalizedHash`, `removedAtMs`) VALUES ('dead_1', 1750000000000)"
        )
        db.query("SELECT removedAtMs FROM removed_config_tombstones WHERE normalizedHash = 'dead_1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1750000000000L, c.getLong(0))
        }

        // 5. Verify column and index parity against exported 3.json Room schema
        val schema3File = resolveSchemaFile("3.json")
        val schema3Root = Json.parseToJsonElement(schema3File.readText()).jsonObject
        val entities = schema3Root["database"]!!.jsonObject["entities"]!!.jsonArray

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
                    val colName = c.getString(1)
                    val notNull = c.getInt(3) == 1
                    actualCols[colName] = notNull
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

    private fun resolveSchemaFile(fileName: String): File {
        val candidates = listOf(
            File("schemas/com.example.data.local.ProxyPulseDatabase/$fileName"),
            File("app/schemas/com.example.data.local.ProxyPulseDatabase/$fileName")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate Room schema $fileName from cwd=${File(".").absolutePath}")
    }

    /**
     * Minimal JVM SupportSQLiteDatabase executing SQL against a real SQLite 3 database file via python3 sqlite3.
     */
    private class PythonSqliteSupportDatabase(private val dbFile: File) : SupportSQLiteDatabase {
        override var version: Int = 1
        override val maximumSize: Long get() = Long.MAX_VALUE
        override var pageSize: Long = 4096L
        override val isReadOnly: Boolean get() = false
        override val isOpen: Boolean get() = true
        override val path: String get() = dbFile.absolutePath
        override val isWriteAheadLoggingEnabled: Boolean get() = false
        override val isDatabaseIntegrityOk: Boolean get() = true
        override val isDbLockedByCurrentThread: Boolean get() = false
        override val attachedDbs: List<android.util.Pair<String, String>>? get() = null

        override fun execSQL(sql: String) {
            runPythonSqlite("exec", sql)
        }

        override fun execSQL(sql: String, bindArgs: Array<out Any?>) {
            throw UnsupportedOperationException("execSQL with bindArgs unused in migration")
        }

        override fun query(query: String): Cursor {
            val rawJson = runPythonSqlite("query", query)
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val cols = root["columns"]!!.jsonArray.map { it.jsonPrimitive.content }.toTypedArray()
            val rows = root["rows"]!!.jsonArray.map { rowEl ->
                rowEl.jsonArray.map { cell ->
                    if (cell.toString() == "null") null else cell.jsonPrimitive.content
                }.toTypedArray()
            }
            return SimpleListCursor(cols, rows)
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
            if (exit != 0) {
                throw IllegalStateException("SQLite execution failed (exit=$exit): $out\nSQL: $sql")
            }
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

    private class SimpleListCursor(
        private val cols: Array<String>,
        private val rows: List<Array<String?>>
    ) : Cursor {
        private var pos = -1
        private var closed = false
        private val extras = android.os.Bundle.EMPTY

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
        override fun getColumnIndexOrThrow(columnName: String?): Int {
            val idx = getColumnIndex(columnName)
            if (idx < 0) throw IllegalArgumentException("Missing column $columnName")
            return idx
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
        override fun getExtras(): android.os.Bundle = extras
        override fun respond(extras: android.os.Bundle?): android.os.Bundle = android.os.Bundle.EMPTY
    }
}

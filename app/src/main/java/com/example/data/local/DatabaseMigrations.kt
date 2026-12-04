package com.example.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object DatabaseMigrations {

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `test_results` ADD COLUMN `outcome` TEXT NOT NULL DEFAULT 'CONFIG_DEAD'"
            )
            db.execSQL(
                "ALTER TABLE `test_results` ADD COLUMN `baselinePassed` INTEGER NOT NULL DEFAULT 1"
            )
            db.execSQL(
                "UPDATE `test_results` SET `outcome` = 'SUCCESS' WHERE `success` = 1"
            )
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `proxy_configs` ADD COLUMN `lastCountedFailureAtMs` INTEGER"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `removed_config_tombstones` (
                    `normalizedHash` TEXT NOT NULL,
                    `removedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`normalizedHash`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_removed_config_tombstones_removedAtMs` ON `removed_config_tombstones` (`removedAtMs`)"
            )
        }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `lastUploadSpeedMbps` REAL")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `packetLossPercent` REAL")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `verificationStatus` TEXT NOT NULL DEFAULT 'UNTESTED'")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `hostCountryCode` TEXT")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `hostCountryFlag` TEXT")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `exitCountryCode` TEXT")
            db.execSQL("ALTER TABLE `proxy_configs` ADD COLUMN `exitCountryFlag` TEXT")

            db.execSQL(
                "UPDATE `proxy_configs` SET `verificationStatus` = 'FULLY_TESTED' WHERE `lastDownloadSpeedMbps` IS NOT NULL"
            )
            db.execSQL(
                "UPDATE `proxy_configs` SET `verificationStatus` = 'PROTOCOL_VALID' WHERE `lastDownloadSpeedMbps` IS NULL AND `lastTestedAtMs` IS NOT NULL AND `consecutiveFailures` = 0 AND `lastLatencyMs` IS NOT NULL"
            )
            db.execSQL(
                "UPDATE `proxy_configs` SET `verificationStatus` = 'FAILED' WHERE `lastTestedAtMs` IS NOT NULL AND `consecutiveFailures` > 0"
            )
            db.execSQL(
                "UPDATE `proxy_configs` SET `hostCountryCode` = `countryCode`, `hostCountryFlag` = `countryFlag` WHERE `countryCode` IS NOT NULL"
            )

            db.execSQL("ALTER TABLE `config_sources` ADD COLUMN `isBuiltIn` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `config_sources` ADD COLUMN `builtInGroup` TEXT")

            db.execSQL("ALTER TABLE `test_results` ADD COLUMN `uploadSpeedMbps` REAL")
            db.execSQL("ALTER TABLE `test_results` ADD COLUMN `packetLossPercent` REAL")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `telegram_proxies` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `normalizedHash` TEXT NOT NULL,
                    `server` TEXT NOT NULL,
                    `port` INTEGER NOT NULL,
                    `secret` TEXT NOT NULL,
                    `remark` TEXT NOT NULL,
                    `sourceId` INTEGER,
                    `sourceName` TEXT NOT NULL,
                    `discoveredAtMs` INTEGER NOT NULL,
                    `lastCheckedAtMs` INTEGER,
                    `lastLatencyMs` INTEGER,
                    `isReachable` INTEGER,
                    `rawUri` TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_telegram_proxies_normalizedHash` ON `telegram_proxies` (`normalizedHash`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_telegram_proxies_sourceId` ON `telegram_proxies` (`sourceId`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `ip_geolocation_cache` (
                    `ip` TEXT NOT NULL,
                    `countryCode` TEXT NOT NULL,
                    `resolvedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`ip`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_ip_geolocation_cache_resolvedAtMs` ON `ip_geolocation_cache` (`resolvedAtMs`)"
            )
        }
    }
}

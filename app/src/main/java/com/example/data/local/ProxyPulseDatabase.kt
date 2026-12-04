package com.example.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.IpGeolocationCacheDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TelegramProxyDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.IpGeolocationCacheEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.RemovedConfigTombstoneEntity
import com.example.data.local.entity.TelegramProxyEntity
import com.example.data.local.entity.TestResultEntity

@Database(
    entities = [
        ProxyConfigEntity::class,
        ConfigSourceEntity::class,
        TestResultEntity::class,
        RemovedConfigTombstoneEntity::class,
        TelegramProxyEntity::class,
        IpGeolocationCacheEntity::class
    ],
    version = 4,
    exportSchema = true
)
@TypeConverters(ProxyRoomConverters::class)
abstract class ProxyPulseDatabase : RoomDatabase() {
    abstract fun proxyConfigDao(): ProxyConfigDao
    abstract fun configSourceDao(): ConfigSourceDao
    abstract fun testResultDao(): TestResultDao
    abstract fun removedConfigTombstoneDao(): RemovedConfigTombstoneDao
    abstract fun telegramProxyDao(): TelegramProxyDao
    abstract fun ipGeolocationCacheDao(): IpGeolocationCacheDao
}

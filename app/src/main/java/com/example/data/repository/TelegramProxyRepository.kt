package com.example.data.repository

import com.example.core.proxy.VpnBypassSocketFactory
import com.example.data.local.dao.TelegramProxyDao
import com.example.data.local.mapper.toDomain
import com.example.data.local.mapper.toEntity
import com.example.domain.model.TelegramProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TelegramProxyRepository @Inject constructor(
    private val telegramProxyDao: TelegramProxyDao,
    private val vpnBypassSocketFactory: VpnBypassSocketFactory
) {
    fun observeAll(): Flow<List<TelegramProxy>> =
        telegramProxyDao.observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun insertDeduplicated(items: List<TelegramProxy>): Int {
        if (items.isEmpty()) return 0
        val rowIds = telegramProxyDao.insertIgnore(items.map { it.toEntity() })
        return rowIds.count { it > 0L }
    }

    suspend fun checkTcpReachability(id: Long, timeoutMs: Int = 3_000): Boolean = withContext(Dispatchers.IO) {
        val entity = telegramProxyDao.getById(id) ?: return@withContext false
        val startNs = System.nanoTime()
        val result = runCatching {
            val socket = vpnBypassSocketFactory.createDirectSocketFactory().createSocket()
            socket.use { s ->
                vpnBypassSocketFactory.protectSocket(s)
                s.connect(InetSocketAddress(entity.server, entity.port), timeoutMs)
            }
        }
        val now = System.currentTimeMillis()
        val latency = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
        val ok = result.isSuccess
        telegramProxyDao.updateCheckResult(
            id = id,
            checkedAtMs = now,
            latencyMs = if (ok) latency else null,
            reachable = ok
        )
        ok
    }

    suspend fun deleteById(id: Long) = telegramProxyDao.deleteById(id)

    suspend fun deleteAll(): Int = telegramProxyDao.deleteAll()
}

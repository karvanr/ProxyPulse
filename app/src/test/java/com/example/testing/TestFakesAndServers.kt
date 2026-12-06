package com.example.testing

import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.RemovedConfigTombstoneEntity
import com.example.data.local.entity.TestResultEntity
import com.example.domain.model.VerificationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class LoopbackRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>
)

sealed interface ScriptedResponse {
    data class Fixed(
        val statusCode: Int,
        val reason: String = "OK",
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val omitContentLength: Boolean = false
    ) : ScriptedResponse

    data class Chunked(
        val statusCode: Int = 200,
        val chunks: List<ByteArray>,
        val headers: Map<String, String> = emptyMap(),
        val chunkDelayMs: Long = 0L
    ) : ScriptedResponse

    data class Stall(
        val stallMs: Long = 20_000L
    ) : ScriptedResponse
}

/**
 * Lightweight in-process HTTP/1.1 loopback test server supporting scripted status codes (204/200/500),
 * explicit Content-Length, true chunked encoding (without Content-Length), redirects, and stalls.
 */
class LoopbackHttpServer(
    private val handler: (LoopbackRequest) -> ScriptedResponse
) : Closeable {

    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "loopback-http-test").apply { isDaemon = true }
    }
    private val activeSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    @Volatile
    private var closed = false

    val port: Int get() = serverSocket.localPort
    val recordedPaths: MutableList<String> = CopyOnWriteArrayList()

    init {
        executor.submit {
            while (!closed) {
                try {
                    val client = serverSocket.accept()
                    activeSockets.add(client)
                    executor.submit { handleClient(client) }
                } catch (_: Throwable) {
                    if (closed) break
                }
            }
        }
    }

    fun url(path: String): String {
        val clean = if (path.startsWith("/")) path else "/$path"
        return "http://127.0.0.1:$port$clean"
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val request = readRequest(input) ?: return
                recordedPaths.add(request.path)

                val response = handler(request)
                val out = s.getOutputStream()
                when (response) {
                    is ScriptedResponse.Stall -> {
                        Thread.sleep(response.stallMs)
                    }

                    is ScriptedResponse.Fixed -> {
                        val headerText = buildString {
                            append("HTTP/1.1 ${response.statusCode} ${response.reason}\r\n")
                            if (!response.omitContentLength && response.statusCode != 204) {
                                append("Content-Length: ${response.body.size}\r\n")
                            }
                            append("Connection: close\r\n")
                            response.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                            append("\r\n")
                        }
                        out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                        if (response.body.isNotEmpty() && response.statusCode != 204) {
                            out.write(response.body)
                        }
                        out.flush()
                    }

                    is ScriptedResponse.Chunked -> {
                        val headerText = buildString {
                            append("HTTP/1.1 ${response.statusCode} OK\r\n")
                            append("Transfer-Encoding: chunked\r\n")
                            append("Connection: close\r\n")
                            response.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                            append("\r\n")
                        }
                        out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        for (chunk in response.chunks) {
                            if (chunk.isEmpty()) continue
                            if (response.chunkDelayMs > 0) {
                                Thread.sleep(response.chunkDelayMs)
                            }
                            out.write("${Integer.toHexString(chunk.size)}\r\n".toByteArray(StandardCharsets.US_ASCII))
                            out.write(chunk)
                            out.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                            out.flush()
                        }
                        out.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                    }
                }
            }
        } catch (_: Throwable) {
            // Expected when client cancels mid-stream or closes socket.
        } finally {
            activeSockets.remove(socket)
        }
    }

    private fun readRequest(input: BufferedInputStream): LoopbackRequest? {
        val headerLines = mutableListOf<String>()
        while (true) {
            val line = readAsciiLine(input) ?: return null
            if (line.isEmpty()) break
            headerLines.add(line)
        }
        if (headerLines.isEmpty()) return null
        val parts = headerLines.first().split(" ")
        val method = parts.getOrElse(0) { "GET" }
        val path = parts.getOrElse(1) { "/" }
        val headers = linkedMapOf<String, String>()
        for (i in 1 until headerLines.size) {
            val idx = headerLines[i].indexOf(':')
            if (idx > 0) {
                headers[headerLines[i].substring(0, idx).trim().lowercase()] =
                    headerLines[i].substring(idx + 1).trim()
            }
        }
        return LoopbackRequest(method, path, headers)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
            }
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.US_ASCII)
            }
            buf.write(b)
        }
    }

    override fun close() {
        closed = true
        runCatching { serverSocket.close() }
        synchronized(activeSockets) {
            activeSockets.forEach { runCatching { it.close() } }
            activeSockets.clear()
        }
        executor.shutdownNow()
    }
}

/**
 * Minimal loopback SOCKS5 NO-AUTH relay forwarding TCP streams to real local endpoints.
 * Lets real OkHttp SOCKS5 calls (`DefaultOkHttpProxiedProbeTransport`) run in unit tests.
 */
class LoopbackSocks5Relay : Closeable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "loopback-socks5").apply { isDaemon = true }
    }
    private val activeSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    @Volatile
    private var closed = false

    val port: Int get() = serverSocket.localPort
    val acceptedConnections = AtomicInteger(0)

    init {
        executor.submit {
            while (!closed) {
                try {
                    val client = serverSocket.accept()
                    activeSockets.add(client)
                    acceptedConnections.incrementAndGet()
                    executor.submit { relayClient(client) }
                } catch (_: Throwable) {
                    if (closed) break
                }
            }
        }
    }

    private fun relayClient(client: Socket) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()

            // Greeting: VER, NMETHODS, METHODS...
            val ver = cIn.read()
            val nMethods = cIn.read()
            if (ver != 0x05 || nMethods <= 0) return
            repeat(nMethods) { cIn.read() }
            cOut.write(byteArrayOf(0x05, 0x00)) // NO AUTH
            cOut.flush()

            // CONNECT request: VER, CMD, RSV, ATYP
            val reqVer = cIn.read()
            val cmd = cIn.read()
            cIn.read() // RSV
            val atyp = cIn.read()
            if (reqVer != 0x05 || cmd != 0x01) return

            val targetHost = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    if (cIn.read(addr) != 4) return
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                0x03 -> {
                    val len = cIn.read()
                    val nameBytes = ByteArray(len)
                    if (cIn.read(nameBytes) != len) return
                    String(nameBytes, StandardCharsets.US_ASCII)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    if (cIn.read(addr) != 16) return
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                else -> return
            }
            val targetPort = (cIn.read() shl 8) or cIn.read()

            upstream = Socket(targetHost, targetPort)
            activeSockets.add(upstream)
            cOut.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
            cOut.flush()

            val uIn = upstream.getInputStream()
            val uOut = upstream.getOutputStream()

            val f1 = executor.submit { pipe(cIn, uOut) }
            val f2 = executor.submit { pipe(uIn, cOut) }
            runCatching { f1.get() }
            runCatching { f2.get() }
        } catch (_: Throwable) {
        } finally {
            upstream?.let { runCatching { it.close() }; activeSockets.remove(it) }
            runCatching { client.close() }
            activeSockets.remove(client)
        }
    }

    private fun pipe(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = src.read(buf)
                if (n == -1) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Throwable) {
        }
    }

    override fun close() {
        closed = true
        runCatching { serverSocket.close() }
        synchronized(activeSockets) {
            activeSockets.forEach { runCatching { it.close() } }
            activeSockets.clear()
        }
        executor.shutdownNow()
    }
}

class InMemoryTombstoneDao : RemovedConfigTombstoneDao {
    private val map = Collections.synchronizedMap(linkedMapOf<String, Long>())

    override suspend fun upsertAll(entries: List<RemovedConfigTombstoneEntity>) {
        entries.forEach { map[it.normalizedHash] = it.removedAtMs }
    }

    override suspend fun getActiveHashes(minValidAtMs: Long): List<String> =
        synchronized(map) {
            map.entries.filter { it.value >= minValidAtMs }.map { it.key }
        }

    override suspend fun deleteExpired(minValidAtMs: Long): Int =
        synchronized(map) {
            val expiredKeys = map.entries.filter { it.value < minValidAtMs }.map { it.key }
            expiredKeys.forEach { map.remove(it) }
            expiredKeys.size
        }

    override suspend fun deleteAll(): Int =
        synchronized(map) {
            val count = map.size
            map.clear()
            count
        }

    fun count(): Int = map.size
}

open class FakeProxyConfigDaoBase : ProxyConfigDao {
    override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = emptyFlow()
    override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
    override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
    override suspend fun getById(id: Long): ProxyConfigEntity? = null
    override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> = emptyList()
    override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> = emptyList()
    override suspend fun getAllNormalizedHashes(): List<String> = emptyList()
    override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> = emptyList()
    override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> = emptyList()
    override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long = 0L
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

open class FakeConfigSourceDaoBase : ConfigSourceDao {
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

open class FakeTestResultDaoBase : TestResultDao {
    override fun observeHistoryForConfig(configId: Long, limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
    override suspend fun getRecentHistoryForConfig(configId: Long, limit: Int): List<TestResultEntity> = emptyList()
    override suspend fun insert(result: TestResultEntity): Long = 0L
    override fun observeRecentResults(limit: Int): Flow<List<TestResultEntity>> = emptyFlow()
    override suspend fun deleteAll(): Int = 0
    override suspend fun trimHistoryForConfig(configId: Long, keepCount: Int) {}
}

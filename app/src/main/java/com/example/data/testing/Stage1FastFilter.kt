package com.example.data.testing

import com.example.core.proxy.VpnBypassSocketFactory
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.testing.TestErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

data class Stage1ProbeOutcome(
    val passed: Boolean,
    val latencyMs: Int? = null,
    val errorReason: TestErrorReason = TestErrorReason.NONE
)

interface Stage1NetworkProber {
    suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress>
    suspend fun connectTcpAndOptionalTls(
        addresses: List<InetAddress>,
        port: Int,
        timeoutMs: Int,
        performTlsHandshake: Boolean,
        sniHost: String?,
        allowInsecure: Boolean
    ): Stage1ProbeOutcome
}

@Singleton
class DefaultStage1NetworkProber(
    private val vpnBypassSocketFactory: VpnBypassSocketFactory,
    private val dnsExecutor: ExecutorService = DEFAULT_DNS_EXECUTOR
) : Stage1NetworkProber {

    @Inject
    constructor(
        vpnBypassSocketFactory: VpnBypassSocketFactory
    ) : this(
        vpnBypassSocketFactory = vpnBypassSocketFactory,
        dnsExecutor = DEFAULT_DNS_EXECUTOR
    )

    override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> {
        val effectiveTimeoutMs = timeoutMs.coerceAtLeast(1).toLong()
        val future = dnsExecutor.submit<List<InetAddress>> {
            try {
                vpnBypassSocketFactory.resolveHost(host).toList()
            } catch (_: UnknownHostException) {
                emptyList()
            }
        }

        return try {
            withContext(Dispatchers.IO) {
                runInterruptible {
                    future.get(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
                }
            }
        } catch (e: CancellationException) {
            future.cancel(true)
            throw e
        } catch (_: TimeoutException) {
            future.cancel(true)
            emptyList()
        } catch (_: Throwable) {
            future.cancel(true)
            emptyList()
        }
    }

    override suspend fun connectTcpAndOptionalTls(
        addresses: List<InetAddress>,
        port: Int,
        timeoutMs: Int,
        performTlsHandshake: Boolean,
        sniHost: String?,
        allowInsecure: Boolean
    ): Stage1ProbeOutcome = withContext(Dispatchers.IO) {
        if (addresses.isEmpty()) {
            return@withContext Stage1ProbeOutcome(passed = false, errorReason = TestErrorReason.DNS_FAILED)
        }

        val candidates = addresses.take(MAX_DNS_ADDRESS_ATTEMPTS)
        val socketFactory = vpnBypassSocketFactory.createDirectSocketFactory()
        var lastError = TestErrorReason.TCP_REFUSED

        for (targetAddr in candidates) {
            val startNs = System.nanoTime()
            try {
                socketFactory.createSocket().use { tcpSocket ->
                    vpnBypassSocketFactory.protectSocket(tcpSocket)
                    tcpSocket.soTimeout = timeoutMs
                    tcpSocket.connect(InetSocketAddress(targetAddr, port), timeoutMs)

                    if (performTlsHandshake) {
                        val sslFactory = vpnBypassSocketFactory.createDirectSslSocketFactory()
                        val sni = sniHost?.trim()?.takeIf { it.isNotEmpty() } ?: targetAddr.hostName
                        val sslSocket = sslFactory.createSocket(
                            tcpSocket,
                            sni,
                            port,
                            true
                        ) as SSLSocket

                        var handshakeFailed = false
                        sslSocket.use { tls ->
                            tls.soTimeout = timeoutMs
                            if (!sniHost.isNullOrBlank() && !isIpLiteral(sniHost)) {
                                val params = tls.sslParameters
                                runCatching {
                                    params.serverNames = listOf(SNIHostName(sniHost))
                                    tls.sslParameters = params
                                }
                            }
                            try {
                                tls.startHandshake()
                            } catch (_: SSLHandshakeException) {
                                // For explicit allowInsecure / REALITY, reaching Certificate exchange confirms TLS.
                                if (!allowInsecure) {
                                    handshakeFailed = true
                                }
                            }
                        }
                        if (handshakeFailed) {
                            lastError = TestErrorReason.TLS_HANDSHAKE_FAILED
                            continue
                        }
                    }
                }

                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                return@withContext Stage1ProbeOutcome(passed = true, latencyMs = elapsedMs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketTimeoutException) {
                lastError = TestErrorReason.TCP_TIMEOUT
            } catch (_: ConnectException) {
                lastError = TestErrorReason.TCP_REFUSED
            } catch (_: SSLHandshakeException) {
                lastError = TestErrorReason.TLS_HANDSHAKE_FAILED
            } catch (_: IOException) {
                lastError = TestErrorReason.TCP_REFUSED
            }
        }

        Stage1ProbeOutcome(passed = false, errorReason = lastError)
    }

    private fun isIpLiteral(value: String): Boolean {
        return value.contains(':') || value.all { it.isDigit() || it == '.' }
    }

    companion object {
        const val MAX_DNS_ADDRESS_ATTEMPTS = 3
        private val threadIndex = AtomicInteger(1)
        private val DEFAULT_DNS_EXECUTOR: ExecutorService = Executors.newFixedThreadPool(16) { runnable ->
            Thread(runnable, "proxypulse-dns-${threadIndex.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    }
}

/**
 * Stage 1 fast pre-filter:
 * - UDP/QUIC protocols ([ProxyProtocol.HYSTERIA2], [ProxyProtocol.TUIC]) and VMess/VLESS configs
 *   using [TransportType.QUIC] or [TransportType.KCP] perform **DNS resolution only** and never
 *   attempt TCP connect.
 * - Remaining TCP protocols perform DNS resolve + TCP connect (trying up to 3 resolved addresses)
 *   + optional TLS handshake.
 */
@Singleton
class Stage1FastFilter @Inject constructor(
    private val prober: Stage1NetworkProber
) {

    suspend fun test(config: ProxyConfig, timeoutMs: Int = 2_500): Stage1ProbeOutcome {
        if (config.protocol == ProxyProtocol.SHADOWSOCKSR ||
            config.server.isBlank() ||
            config.port !in 1..65535
        ) {
            return Stage1ProbeOutcome(passed = false, errorReason = TestErrorReason.CONFIG_INVALID)
        }

        val dnsStartNs = System.nanoTime()
        val resolved = try {
            prober.resolveDns(config.server, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }

        if (resolved.isEmpty()) {
            return Stage1ProbeOutcome(passed = false, errorReason = TestErrorReason.DNS_FAILED)
        }

        if (isUdpQuicConfig(config)) {
            val dnsMs = ((System.nanoTime() - dnsStartNs) / 1_000_000L).toInt().coerceAtLeast(1)
            return Stage1ProbeOutcome(passed = true, latencyMs = dnsMs)
        }

        val needsTls = config.security == SecurityType.TLS ||
            config.security == SecurityType.REALITY ||
            config.protocol == ProxyProtocol.TROJAN
        val sniHost = config.sni?.takeIf { it.isNotBlank() } ?: config.host?.takeIf { it.isNotBlank() }
        // REALITY presents the target masquerade SNI's real certificate, or a spoofed handshake unless using sing-box ClientHello.
        val allowInsecureCert = config.allowInsecure || config.security == SecurityType.REALITY

        return prober.connectTcpAndOptionalTls(
            addresses = resolved,
            port = config.port,
            timeoutMs = timeoutMs,
            performTlsHandshake = needsTls,
            sniHost = sniHost,
            allowInsecure = allowInsecureCert
        )
    }

    companion object {
        fun isUdpQuicProtocol(protocol: ProxyProtocol): Boolean =
            protocol == ProxyProtocol.HYSTERIA2 || protocol == ProxyProtocol.TUIC

        fun isUdpQuicConfig(config: ProxyConfig): Boolean {
            if (isUdpQuicProtocol(config.protocol)) return true
            if (config.protocol == ProxyProtocol.VMESS || config.protocol == ProxyProtocol.VLESS) {
                return config.transport == TransportType.QUIC || config.transport == TransportType.KCP
            }
            return false
        }
    }
}

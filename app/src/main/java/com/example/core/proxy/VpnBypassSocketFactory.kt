package com.example.core.proxy

import android.net.Network
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

/**
 * Abstraction for bypassing an active TUN VPN when performing direct connectivity checks
 * (BaselineCheck, Stage 1 TCP/TLS probes) and when the proxy core opens outbound sockets.
 * [com.example.vpn.ProxyVpnService] registers its `VpnService.protect(Socket)`,
 * `VpnService.protect(Int)`, and underlying physical [Network] here while connected.
 */
interface VpnBypassSocketFactory {
    fun resolveHost(host: String): Array<InetAddress>
    fun createDirectSocketFactory(): SocketFactory
    fun createDirectSslSocketFactory(): SSLSocketFactory
    fun protectSocket(socket: Socket): Boolean
    fun protectFd(fd: Int): Boolean = true
    fun setActiveVpnProtector(
        protector: ((Socket) -> Boolean)?,
        underlyingNetworkProvider: (() -> Network?)?
    )
    fun setActiveVpnFdProtector(fdProtector: ((Int) -> Boolean)?) {}
}

@Singleton
class DefaultVpnBypassSocketFactory @Inject constructor() : VpnBypassSocketFactory {

    private val protectorRef = AtomicReference<((Socket) -> Boolean)?>(null)
    private val networkProviderRef = AtomicReference<(() -> Network?)?>(null)
    private val fdProtectorRef = AtomicReference<((Int) -> Boolean)?>(null)

    override fun setActiveVpnProtector(
        protector: ((Socket) -> Boolean)?,
        underlyingNetworkProvider: (() -> Network?)?
    ) {
        protectorRef.set(protector)
        networkProviderRef.set(underlyingNetworkProvider)
    }

    override fun setActiveVpnFdProtector(fdProtector: ((Int) -> Boolean)?) {
        fdProtectorRef.set(fdProtector)
    }

    override fun resolveHost(host: String): Array<InetAddress> {
        val network = networkProviderRef.get()?.invoke()
        if (network != null) {
            return try {
                network.getAllByName(host)
            } catch (_: Throwable) {
                InetAddress.getAllByName(host)
            }
        }
        return InetAddress.getAllByName(host)
    }

    override fun protectSocket(socket: Socket): Boolean {
        val network = networkProviderRef.get()?.invoke()
        if (network != null) {
            try {
                network.bindSocket(socket)
                return true
            } catch (_: IOException) {
                // Fall back to VpnService.protect callback below.
            }
        }
        return protectorRef.get()?.invoke(socket) ?: true
    }

    override fun protectFd(fd: Int): Boolean {
        val protector = fdProtectorRef.get() ?: return true
        return protector.invoke(fd)
    }

    override fun createDirectSocketFactory(): SocketFactory {
        return ProtectedSocketFactory(
            delegate = SocketFactory.getDefault(),
            protector = ::protectSocket
        )
    }

    override fun createDirectSslSocketFactory(): SSLSocketFactory {
        return SSLSocketFactory.getDefault() as SSLSocketFactory
    }

    private class ProtectedSocketFactory(
        private val delegate: SocketFactory,
        private val protector: (Socket) -> Boolean
    ) : SocketFactory() {

        override fun createSocket(): Socket {
            return delegate.createSocket().also { protector(it) }
        }

        override fun createSocket(host: String, port: Int): Socket {
            val s = createSocket()
            s.connect(java.net.InetSocketAddress(host, port))
            return s
        }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
            val s = createSocket()
            s.bind(java.net.InetSocketAddress(localHost, localPort))
            s.connect(java.net.InetSocketAddress(host, port))
            return s
        }

        override fun createSocket(host: InetAddress, port: Int): Socket {
            val s = createSocket()
            s.connect(java.net.InetSocketAddress(host, port))
            return s
        }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket {
            val s = createSocket()
            s.bind(java.net.InetSocketAddress(localAddress, localPort))
            s.connect(java.net.InetSocketAddress(address, port))
            return s
        }
    }
}

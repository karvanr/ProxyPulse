package com.example.core.proxy

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.nekohasekai.libbox.InterfaceUpdateListener
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RealLibboxRuntimeTest {

    @Test
    fun `RealLibboxRuntime reports unavailable safely on host JVM without crashing across repeat checks`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtime = RealLibboxRuntime(context)

        // Host Linux JVM cannot dlopen Android ABI libbox.so; must cleanly report false twice
        // (first UnsatisfiedLinkError, subsequent NoClassDefFoundError/LinkageError).
        assertFalse(runtime.isAvailable)
        assertFalse(runtime.isAvailable)

        val setupRes = runtime.setup(runtime.defaultSetupOptions())
        assertTrue(setupRes.isFailure)
        val setupErr = setupRes.exceptionOrNull() as ProxyCoreException
        assertEquals(ProxyCoreErrorKind.CORE_RUNTIME, setupErr.kind)

        val startRes = runtime.startService(
            configJson = "{}",
            platformCallbacks = object : LibboxPlatformCallbacks {
                override fun openTun(options: TunInterfaceOptions): Result<Int> = Result.success(1)
                override fun protectSocketFd(fd: Int): Boolean = true
                override fun startInterfaceMonitor(listener: DefaultInterfaceListener) {}
                override fun stopInterfaceMonitor() {}
                override fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo? = null
            }
        )
        assertTrue(startRes.isFailure)
        val startErr = startRes.exceptionOrNull() as ProxyCoreException
        assertEquals(ProxyCoreErrorKind.CORE_RUNTIME, startErr.kind)

        // stopService on unknown handle is a safe no-op
        runtime.stopService(LibboxServiceHandle(handleId = "non-existent", isVpnMode = false))
        assertNull(runtime.readTrafficStats(LibboxServiceHandle(handleId = "non-existent", isVpnMode = false)))
        assertNull(runtime.probeLatencyBatch(emptyList(), "https://www.gstatic.com/generate_204", 3000))
    }

    @Test
    fun `SingBoxProxyCore injected with RealLibboxRuntime handles unavailable host runtime gracefully`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val realRuntime = RealLibboxRuntime(context)
        val core = SingBoxProxyCore(
            realRuntime = realRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory()
        )

        assertFalse(core.isCoreBinaryAvailable())
        assertTrue(core.coreName.contains(SingBoxConfigBuilder.TARGET_SING_BOX_VERSION))
        core.stopVpn()
    }

    @Test
    fun `RealLibboxRuntime classifies sing-box errors accurately`() {
        val oom = RealLibboxRuntime.classifyLibboxError(OutOfMemoryError("heap"), "fallback")
        assertEquals(ProxyCoreErrorKind.OOM, oom.kind)

        val portBind = RealLibboxRuntime.classifyLibboxError(
            Exception("listen tcp 127.0.0.1:1080: bind: address already in use"),
            "fallback"
        )
        assertEquals(ProxyCoreErrorKind.PORT_BIND, portBind.kind)

        val cfgInvalid = RealLibboxRuntime.classifyLibboxError(
            Exception("decode config: json: unknown field \"fragment\""),
            "fallback"
        )
        assertEquals(ProxyCoreErrorKind.CONFIG_INVALID, cfgInvalid.kind)

        val runtimeErr = RealLibboxRuntime.classifyLibboxError(
            Exception("unexpected tun teardown"),
            "fallback"
        )
        assertEquals(ProxyCoreErrorKind.CORE_RUNTIME, runtimeErr.kind)
    }

    @Test
    fun `RealLibboxRuntime formats CIDR addresses stripping zone IDs and builds Linux link flags`() {
        assertEquals("192.168.1.10/24", RealLibboxRuntime.formatCidrAddress("192.168.1.10", 24))
        assertEquals("fe80::1/64", RealLibboxRuntime.formatCidrAddress("fe80::1%wlan0", 64))
        assertNull(RealLibboxRuntime.formatCidrAddress("192.168.1.10", 64))
        assertNull(RealLibboxRuntime.formatCidrAddress("", 24))

        val wifiFlags = RealLibboxRuntime.toLinuxLinkFlags(
            isUp = true,
            isLoopback = false,
            isPointToPoint = false,
            supportsMulticast = true
        )
        val expected = RealLibboxRuntime.IFF_UP or
            RealLibboxRuntime.IFF_RUNNING or
            RealLibboxRuntime.IFF_BROADCAST or
            RealLibboxRuntime.IFF_MULTICAST
        assertEquals(expected, wifiFlags)
    }

    @Test
    fun `RealLibboxRuntime forwards default interface updates including null reset sentinel`() {
        val events = mutableListOf<String>()
        val listener = object : InterfaceUpdateListener {
            override fun updateDefaultInterface(name: String, index: Int, isExpensive: Boolean, isConstrained: Boolean) {
                events.add("$name:$index:$isExpensive:$isConstrained")
            }
            override fun updateNetworkPath(path: String) = Unit
        }

        RealLibboxRuntime.forwardDefaultInterfaceUpdate(
            listener,
            UnderlyingInterfaceInfo(interfaceName = "wlan0", interfaceIndex = 12, isMetered = false)
        )
        RealLibboxRuntime.forwardDefaultInterfaceUpdate(listener, null)
        RealLibboxRuntime.forwardDefaultInterfaceUpdate(
            listener,
            UnderlyingInterfaceInfo(interfaceName = "rmnet0", interfaceIndex = -1, isMetered = true)
        )

        assertEquals(
            listOf("wlan0:12:false:false", ":-1:false:false", ":-1:false:false"),
            events
        )
    }

    @Test
    fun `RealLibboxRuntime keeps workingPath in internal filesDir and cleans stale bbolt cache files on setup`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtime = RealLibboxRuntime(context)
        val options = runtime.defaultSetupOptions()

        assertTrue(options.workingPath.startsWith(context.filesDir.absolutePath))

        val baseCache = java.io.File(options.basePath, "cache.db").apply { parentFile?.mkdirs(); writeText("corrupt") }
        val workCache = java.io.File(options.workingPath, "cache.db").apply { parentFile?.mkdirs(); writeText("corrupt") }
        val vpnCache = java.io.File(options.workingPath, "vpn_cache.db").apply { writeText("corrupt") }
        val probeDir = java.io.File(options.tempPath, "probe_caches").apply { mkdirs() }
        val probeFile = java.io.File(probeDir, "probe_99.db").apply { writeText("corrupt") }

        runtime.setup(options)

        assertFalse(baseCache.exists())
        assertFalse(workCache.exists())
        assertFalse(vpnCache.exists())
        assertFalse(probeFile.exists())
    }
}

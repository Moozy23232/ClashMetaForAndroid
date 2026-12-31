package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.net.*
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowLog
import org.robolectric.Shadows.shadowOf
import java.net.Inet6Address
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [NetworkObserveTest.Manager::class])
class NetworkObserveTest {
    class ProxyOnly : Service() {
        override fun onBind(intent: Intent?) = null
    }

    @Implements(ConnectivityManager::class)
    class Manager {
        @Implementation
        fun registerNetworkCallback(request: NetworkRequest, handler: ConnectivityManager.NetworkCallback) {
            callback = handler
        }

        @Implementation
        fun unregisterNetworkCallback(handler: ConnectivityManager.NetworkCallback) {
            assertSame(callback, handler)
            callback = null
        }

        @Implementation
        fun getNetworkCapabilities(network: Network): NetworkCapabilities? {
            reads++
            return caps[network]
        }

        companion object {
            var callback: ConnectivityManager.NetworkCallback? = null
            var reads = 0
            val caps = mutableMapOf<Network, NetworkCapabilities>()
        }
    }

    private val wifi = ShadowNetwork.newInstance(11)
    private val mobile = ShadowNetwork.newInstance(12)
    private val updates = mutableListOf<List<String>>()
    private val forwarded = mutableListOf<Network>()
    private val callback get() = requireNotNull(Manager.callback)

    private fun transport(network: Network, kind: Int, report: Boolean = true) {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(kind)
        Manager.caps[network] = capabilities
        if (report) callback.onCapabilitiesChanged(network, capabilities)
    }

    private fun servers(vararg addresses: String) = LinkProperties().apply {
        setDnsServers(addresses.map(InetAddress::getByName))
    }

    private fun start(network: Network, type: Int, address: String, report: Boolean = true) {
        callback.onAvailable(network)
        transport(network, type, report)
        callback.onLinkPropertiesChanged(network, servers(address))
    }

    private fun exercise(vpn: Boolean = true, check: () -> Unit) = runBlocking {
        Manager.caps.clear()
        Manager.reads = 0
        val service = if (vpn) Robolectric.buildService(VpnService::class.java).create().get()
            else Robolectric.buildService(ProxyOnly::class.java).create().get()
        val module = NetworkObserveModule(service) { updates.add(it) }
        val runner = launch(Dispatchers.Unconfined) { module.execute() }
        val events = launch(Dispatchers.Unconfined) {
            while (isActive) select<Unit> { module.onEvent { forwarded.add(it) } }
        }
        try {
            check()
        } finally {
            runner.cancelAndJoin()
            events.cancelAndJoin()
        }
        assertNull(Manager.callback)
        assertEquals(emptyList<String>(), updates.last())
    }

    @Config(sdk = [28, 29, 35])
    @Test fun repeatedLinkCallbacksDoNotRepeatWork() = exercise {
        start(mobile, NetworkCapabilities.TRANSPORT_CELLULAR, "192.0.2.1")
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.2")
        val link = servers("192.0.2.2")
        Manager.reads = 0
        forwarded.clear()
        val logs = ShadowLog.getLogs().size
        repeat(500) { callback.onLinkPropertiesChanged(wifi, link) }
        assertEquals(2, updates.size)
        assertEquals(0, Manager.reads)
        assertEquals(logs, ShadowLog.getLogs().size)
        assertEquals(if (Build.VERSION.SDK_INT == 28) 500 else 0, forwarded.size)
    }

    @Config(sdk = [23, 28])
    @Test fun legacyVpnKeepsEveryUnderlyingNetworkEvent() = exercise {
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.1", false)
        start(mobile, NetworkCapabilities.TRANSPORT_CELLULAR, "192.0.2.2", false)
        callback.onLosing(wifi, 30_000)
        callback.onLost(wifi)
        assertTrue(Manager.reads > 0)
        assertEquals(listOf(wifi, mobile, wifi, wifi), forwarded)
        assertEquals(listOf("192.0.2.1:53", "192.0.2.2:53"), updates.map { it.single() })
    }

    @Config(sdk = [28, 35])
    @Test fun proxyOnlyStillPublishesDnsButDoesNotQueueUnderlyingEvents() = exercise(false) {
        start(mobile, NetworkCapabilities.TRANSPORT_CELLULAR, "192.0.2.1")
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.2")
        callback.onLosing(wifi, 30_000)
        callback.onLost(wifi)
        callback.onLost(mobile)
        assertEquals(listOf("192.0.2.1:53", "192.0.2.2:53", "192.0.2.1:53"),
            updates.map { it.single() })
        assertTrue(forwarded.isEmpty())
    }

    @Test fun transportChangeLossAndReuseDoNotStickToCachedPriority() = exercise {
        start(mobile, NetworkCapabilities.TRANSPORT_CELLULAR, "192.0.2.1")
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.2")
        transport(wifi, NetworkCapabilities.TRANSPORT_VPN)
        callback.onLinkPropertiesChanged(wifi, servers("192.0.2.2"))
        assertEquals(listOf("192.0.2.1:53"), updates.last())
        callback.onLost(wifi)
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.3", false)
        assertEquals(listOf("192.0.2.3:53"), updates.last())
        callback.onLost(wifi)
        assertEquals(listOf("192.0.2.1:53"), updates.last())
    }

    @Test fun aNewDnsServerOnStandbyIsUsedAfterWifiDrops() = exercise {
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.2")
        start(mobile, NetworkCapabilities.TRANSPORT_CELLULAR, "192.0.2.1")
        callback.onLinkPropertiesChanged(mobile, servers("192.0.2.3"))
        assertEquals(listOf("192.0.2.2:53"), updates.single())
        callback.onLost(wifi)
        assertEquals(listOf("192.0.2.3:53"), updates.last())
        assertEquals(2, updates.size)
        assertEquals(0, Manager.reads)
    }

    @Test fun addressOrderAndLinkLocalScopeMatter() = exercise {
        start(wifi, NetworkCapabilities.TRANSPORT_WIFI, "192.0.2.1")
        for (scope in listOf(4, 4, 7)) {
            val link = servers("192.0.2.1")
            link.setDnsServers(link.dnsServers + Inet6Address.getByAddress(null, InetAddress.getByName("fe80::1").address, scope))
            callback.onLinkPropertiesChanged(wifi, link)
        }
        assertEquals(3, updates.size)
        assertTrue(updates.last().last().endsWith("%7]:53"))
        callback.onLinkPropertiesChanged(wifi, servers("192.0.2.1", "192.0.2.2"))
        callback.onLinkPropertiesChanged(wifi, servers("192.0.2.2", "192.0.2.1"))
        assertEquals(listOf("192.0.2.2:53", "192.0.2.1:53"), updates.last())
        callback.onLinkPropertiesChanged(wifi, LinkProperties())
        assertEquals(5, updates.size)
    }
}

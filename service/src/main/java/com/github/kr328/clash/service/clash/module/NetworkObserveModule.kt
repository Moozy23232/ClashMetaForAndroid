package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.net.*
import android.os.Build
import android.os.SystemClock
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.service.util.asSocketAddressText
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class NetworkObserveModule(
    service: Service,
    private val updateDns: (List<String>) -> Unit = { Clash.notifyDnsChanged(it) },
) : Module<Network>(service) {
    private val connectivity = service.getSystemService<ConnectivityManager>()!!
    // Only the API 22–28 VPN service uses these events to set underlying networks.
    private val networks = if (service is VpnService && Build.VERSION.SDK_INT in 22..28)
        Channel<Network>(Channel.UNLIMITED) else null
    private val request = NetworkRequest.Builder().apply {
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            addCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND)
        }
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
    }.build()

    private class NetworkInfo(
        @Volatile var priority: Int? = null,
        @Volatile var losingMs: Long = Long.MIN_VALUE,
        @Volatile var dnsList: List<InetAddress> = emptyList()
    ) {
        fun isAvailable(): Boolean = losingMs < SystemClock.elapsedRealtime()
    }

    private val networkInfos = ConcurrentHashMap<Network, NetworkInfo>()

    @Volatile
    private var curDnsList = emptyList<InetAddress>()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.i("NetworkObserve onAvailable network=$network")
            networkInfos[network] = NetworkInfo()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            // Since O the framework supplies this snapshot immediately after onAvailable.
            // A synchronous lookup from inside the callback can be stale during handovers.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                networkInfos[network]?.priority = transportPriority(networkCapabilities)
            }
        }

        override fun onLosing(network: Network, maxMsToLive: Int) {
            Log.i("NetworkObserve onLosing network=$network")
            networkInfos[network]?.losingMs = SystemClock.elapsedRealtime() + maxMsToLive
            notifyDnsChange()

            networks?.trySend(network)
        }

        override fun onLost(network: Network) {
            Log.i("NetworkObserve onLost network=$network")
            networkInfos.remove(network)
            notifyDnsChange()

            networks?.trySend(network)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            networkInfos[network]?.dnsList = linkProperties.dnsServers
            notifyDnsChange()

            networks?.trySend(network)
        }

        override fun onUnavailable() {
            Log.i("NetworkObserve onUnavailable")
        }
    }

    private fun register(): Boolean {
        Log.i("NetworkObserve start register")
        return try {
            connectivity.registerNetworkCallback(request, callback)

            true
        } catch (e: Exception) {
            Log.w("NetworkObserve register failed", e)

            false
        }
    }

    private fun unregister(): Boolean {
        Log.i("NetworkObserve start unregister")
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w("NetworkObserve unregister failed", e)
        }

        return false
    }

    private fun transportPriority(capabilities: NetworkCapabilities?): Int {
        // calculate priority based on transport type, available state
        // lower value means higher priority
        // wifi > ethernet > usb tethering > bluetooth tethering > cellular > satellite > other
        return when {
            capabilities == null -> 100
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> 90
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 0
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 1
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> 2
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> 3
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 4
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE) -> 5
            // TRANSPORT_LOWPAN / TRANSPORT_THREAD / TRANSPORT_WIFI_AWARE are not for general internet access, which will not set as default route.
            else -> 20
        }
    }

    private fun sameServers(previous: List<InetAddress>, selected: List<InetAddress>): Boolean {
        if (previous.size != selected.size) return false
        for (i in selected.indices) {
            val address = selected[i]
            val old = previous[i]
            if (address != old) return false
            // Inet6Address.equals ignores the interface scope of a link-local address.
            if (address is Inet6Address && (old as? Inet6Address)?.scopeId != address.scopeId) return false
        }
        return true
    }

    private fun notifyDnsChange() {
        val selected = networkInfos.asSequence().minByOrNull { (network, info) ->
            val priority = info.priority ?: transportPriority(connectivity.getNetworkCapabilities(network))
            priority + if (info.isAvailable()) 0 else 10
        }?.value?.dnsList ?: return
        if (selected.isEmpty()) return
        if (sameServers(curDnsList, selected)) return

        curDnsList = selected.toList()
        updateDns(selected.map { it.asSocketAddressText(53) })
    }

    override suspend fun run() {
        register()

        try {
            val events = networks ?: awaitCancellation()
            for (network in events) enqueueEvent(network)
        } finally {
            withContext(NonCancellable) {
                unregister()

                Log.i("NetworkObserve dns = []")
                updateDns(emptyList())
            }
        }
    }
}

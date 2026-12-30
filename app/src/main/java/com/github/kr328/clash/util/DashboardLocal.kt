package com.github.kr328.clash.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Debug
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.design.view.DashboardWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address

/** Local snapshots only on foreground, returning to the dashboard, adding a card or manual refresh. */
internal suspend fun MainDesign.loadLocalWidgets() {
    if (shows(DashboardWidget.LocalIp)) {
        val addresses = withContext(Dispatchers.IO) { localAddresses(context) }
        setWidget(DashboardWidget.LocalIp, addresses, context.getString(R.string.widget_local_hint))
    }
    if (shows(DashboardWidget.Memory)) {
        // Debug.getPss() covers this UI process only, not the separate service or core.
        val memory = withContext(Dispatchers.IO) { Debug.getPss().takeIf { it > 0 }?.times(1024) }
        setWidget(DashboardWidget.Memory, memory?.toBytesString(), context.getString(R.string.widget_pss))
    }
}

@Suppress("DEPRECATION")
private fun localAddresses(context: Context): String? = try {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    cm.allNetworks.flatMap { network ->
        val caps = cm.getNetworkCapabilities(network) ?: return@flatMap emptyList()
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) return@flatMap emptyList()
        cm.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
    }.filterNot { it.isLoopbackAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }
        .sortedBy { it !is Inet4Address }
        .mapNotNull { it.hostAddress?.substringBefore('%') }
        .distinct().joinToString("\n").ifBlank { null }
} catch (_: SecurityException) {
    null
}

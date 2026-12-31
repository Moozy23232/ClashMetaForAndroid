package com.github.kr328.clash.util

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Process
import android.view.View
import androidx.core.content.ContextCompat
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.StatusClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Checks the app's effective network, never a nominated node or an underlying interface. */
internal class ExitIpController(
    private val scope: CoroutineScope,
    private val dashboard: MainDesign,
    private val store: UiStore,
    private val statusClient: StatusClient,
    lookup: (suspend () -> Observation?)? = null,
    identify: (suspend () -> ExitRoute?)? = null,
    private val memory: ExitRefresh.Memory<Observation> = processMemory,
    private val running: () -> Boolean,
) {
    private val context = dashboard.context
    private val connections = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var details: String? = null
    private val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    data class Observation(val source: ExitSource, val result: ExitIpProbe.Result)

    companion object {
        private val processMemory = ExitRefresh.Memory<Observation>()
    }

    private val observeSystem = identify == null
    val refresh: ExitRefresh<Observation> = ExitRefresh(
        scope, { supported && dashboard.exitVisible && store.automaticExitCheck },
        identify ?: ::route, { key -> if (lookup != null) lookup() else query(key) }, memory, ::render,
    )
    private var foreground = false
    private var firstNotice: Snackbar? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var proxyReceiver: BroadcastReceiver? = null
    private val networkEvents = ExitNetworkEvents()
    private var checkedNetwork: ExitNetwork? = null

    init {
        dashboard.onExitVisibilityChanged = { setForeground(foreground) }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        val visible = active && dashboard.exitVisible
        val automatic = supported && visible && store.automaticExitCheck
        if (automatic && store.needsExitNotice) {
            // Do not register a callback or allow a service event to race the disclosure.
            refresh.stop()
            if (firstNotice == null) showFirstNotice()
            return
        }
        dismissFirstNotice()
        observeNetwork(automatic)
        if (!dashboard.exitVisible || !store.automaticExitCheck) refresh.clear()
        if (visible) refresh.start() else refresh.stop()
    }

    private fun dismissFirstNotice() {
        val old = firstNotice ?: return
        firstNotice = null
        old.dismiss()
    }

    private fun showFirstNotice() {
        val activity = context as? Activity ?: return
        val host = activity.findViewById<View>(android.R.id.content) ?: return
        val notice = Snackbar.make(context, host, context.getString(R.string.exit_probe_first_notice), 5000)
            .setTextMaxLines(10)
        activity.findViewById<View>(R.id.bottom_nav_overlay)?.let { notice.setAnchorView(it) }
        notice.setAction(R.string.exit_probe_disable) {
            if (firstNotice === notice) {
                store.automaticExitCheck = false
                setForeground(foreground)
            }
        }
        notice.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(bar: Snackbar, event: Int) {
                if (firstNotice !== bar) return
                firstNotice = null
                if (!foreground || !dashboard.exitVisible) return
                // If another message interrupted this one, wait for the next entry.
                if (event != DISMISS_EVENT_TIMEOUT && event != DISMISS_EVENT_SWIPE) return
                store.exitNoticeShown = true
                setForeground(true)
            }
        })
        firstNotice = notice
        notice.show()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun path(network: Network, caps: NetworkCapabilities): ExitNetwork {
        var flags = 0
        for (type in NetworkCapabilities.TRANSPORT_CELLULAR..NetworkCapabilities.TRANSPORT_VPN) {
            if (caps.hasTransport(type)) flags = flags or (1 shl type)
        }
        // The public SDK exposes the default handle and transports, including
        // transport changes Android propagates to a VPN with a stable handle.
        val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val owner = when {
            !vpn -> ExitNetwork.Owner.UNKNOWN
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> ExitNetwork.Owner.LEGACY
            caps.ownerUid == Process.myUid() -> ExitNetwork.Owner.OURS
            caps.ownerUid < 0 -> ExitNetwork.Owner.UNKNOWN
            else -> ExitNetwork.Owner.OTHER
        }
        return ExitNetwork(
            network.networkHandle, flags,
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            notVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            vpn = vpn, owner = owner,
            proxy = connections?.defaultProxy?.let {
                ExitProxy(it.host, it.port, it.pacFileUrl?.toString(), it.exclusionList.orEmpty().toList())
            },
            bound = connections?.boundNetworkForProcess != null,
        )
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun currentPath(): ExitNetwork? {
        val network = connections?.activeNetwork ?: return null
        return path(network, connections.getNetworkCapabilities(network) ?: return null)
    }

    // Register only while a visible, consented widget can act on the event. Ignore the
    // initial callback, signal strength, bandwidth and capability churn on the same path.
    private fun observeNetwork(enabled: Boolean) {
        val manager = connections ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !observeSystem) return
        if (!enabled) {
            proxyReceiver?.let { runCatching { context.unregisterReceiver(it) } }
            proxyReceiver = null
            val old = callback ?: return
            callback = null
            networkEvents.update(null)
            runCatching { manager.unregisterNetworkCallback(old) }
            return
        }
        if (callback != null) return
        networkEvents.update(runCatching { currentPath() }.getOrNull())
        fun changed(sender: ConnectivityManager.NetworkCallback) {
            scope.launch(Dispatchers.Main.immediate) {
                if (callback !== sender || !foreground) return@launch
                val current = runCatching { currentPath() }.getOrNull()
                if (networkEvents.update(current)) refresh.networkChanged()
            }
        }
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed(this)
            override fun onLost(network: Network) = changed(this)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed(this)
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = changed(this)
        }
        callback = observer
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) manager.registerDefaultNetworkCallback(observer)
            else manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), observer)
        }.onFailure { callback = null; return }
        // A global/PAC proxy can change without changing the default network handle.
        // Ignore intent payloads. Only the effective settings read back from Android count.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = changed(observer)
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver,
                IntentFilter(android.net.Proxy.PROXY_CHANGE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            proxyReceiver = receiver
        }
    }

    private suspend fun route(): ExitPath {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || dashboard.pendingPowerTarget != null)
            return ExitBlock.SERVICE
        val status = withContext(Dispatchers.IO) { statusClient.runtimeStatus() } ?: return ExitBlock.SERVICE
        if (dashboard.pendingPowerTarget != null || (status.running && !status.profileReady))
            return ExitBlock.SERVICE
        val network = connections?.activeNetwork ?: return ExitBlock.DEFAULT
        val caps = connections.getNetworkCapabilities(network) ?: return ExitBlock.CAPABILITIES
        val current = path(network, caps)
        checkedNetwork = current
        val result = current.check(running(), status.running, status.vpnReady, status.startedAt,
            status.revision, memory.lastSigmaVpn)
        if (result is ExitRoute) memory.lastSigmaVpn = result.network.takeIf { result.session != null }
        return result
    }

    private suspend fun query(key: ExitRoute): Observation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        if (dashboard.pendingPowerTarget != null || running() != (key.session != null)) return null
        val expected = checkedNetwork ?: return null
        // Only a dispatch can consume an event. A late post-request read must not
        // suppress the callback that schedules a check on the new default route.
        networkEvents.update(expected)
        return withContext(Dispatchers.IO) {
            // Validate after any wait for an IO worker, next to URL.openConnection().
            val active = connections?.activeNetwork ?: return@withContext null
            if (active.networkHandle != key.network) return@withContext null
            val caps = connections.getNetworkCapabilities(active) ?: return@withContext null
            if (path(active, caps) != expected) return@withContext null
            Observation(key.source, ExitIpProbe.query(key.networkToPin(active)))
        }
    }

    fun tap() {
        if (supported && dashboard.exitVisible && store.automaticExitCheck && !store.needsExitNotice) {
            refresh.manual()
        } else showDetails()
    }

    fun showDetails() {
        val enabled = store.automaticExitCheck
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.exit_probe_title)
            .setNegativeButton(R.string.close, null)
        if (!supported) {
            dialog.setMessage(R.string.exit_probe_unsupported).show()
            return
        }
        val first = store.needsExitNotice
        if (first) dismissFirstNotice()
        dialog.setMessage(listOfNotNull(
            if (refresh.restored) context.getString(R.string.probe_last_result) else null,
            details,
            context.getString(R.string.exit_probe_notice),
            context.getString(R.string.exit_probe_auto_notice),
            context.getString(R.string.exit_probe_estimate),
        ).joinToString("\n\n"))
            .setPositiveButton(if (enabled) R.string.exit_probe_disable else R.string.exit_probe_enable) { _, _ ->
                store.automaticExitCheck = !enabled
                setForeground(foreground)
                if (!enabled) refresh.manual()
            }
            .setNeutralButton(if (enabled) R.string.exit_probe_refresh else R.string.exit_probe_once) { _, _ ->
                if (first) {
                    store.exitNoticeShown = true
                    setForeground(foreground)
                }
                refresh.manual()
            }
            .setOnDismissListener {
                if (first && store.needsExitNotice) {
                    store.exitNoticeShown = true
                    setForeground(foreground)
                }
            }
            .show()
    }

    private fun render(state: ExitRefresh.State<Observation>) = with(context) {
        details = null
        when (state) {
            ExitRefresh.State.Idle -> dashboard.setExitProbe(getString(when {
                !supported -> R.string.exit_probe_unsupported
                running() -> R.string.exit_probe_title
                else -> R.string.exit_probe_system
            }), holdCountry = foreground && dashboard.exitVisible && store.automaticExitCheck)
            ExitRefresh.State.Checking -> dashboard.setExitProbe(getString(R.string.exit_probe_checking), checking = true)
            is ExitRefresh.State.Unavailable -> {
                details = getString(when (state.reason) {
                    ExitBlock.SERVICE -> R.string.path_service
                    ExitBlock.DEFAULT -> R.string.path_default
                    ExitBlock.CAPABILITIES -> R.string.path_capabilities
                    ExitBlock.RELEASING -> R.string.path_releasing
                    ExitBlock.OTHER_VPN -> R.string.path_vpn
                    ExitBlock.PROXY -> R.string.path_proxy
                    ExitBlock.BOUND -> R.string.path_bound
                    ExitBlock.CHANGED -> R.string.path_changed
                })
                dashboard.setExitProbe(getString(when (state.reason) {
                    ExitBlock.DEFAULT -> R.string.path_no_network
                    ExitBlock.SERVICE, ExitBlock.RELEASING -> R.string.path_switching
                    else -> R.string.path_unconfirmed
                }))
            }
            is ExitRefresh.State.Failed -> {
                details = getString(state.problem.messageId)
                dashboard.setExitProbe(getString(R.string.exit_probe_failed))
            }
            is ExitRefresh.State.Success -> {
                val (source, info) = state.result
                val type = getString(when (info.type) {
                    ExitIpProbe.Type.RESIDENTIAL -> R.string.exit_probe_residential
                    ExitIpProbe.Type.HOSTING -> R.string.exit_probe_hosting
                    ExitIpProbe.Type.MOBILE -> R.string.exit_probe_mobile
                    ExitIpProbe.Type.UNKNOWN -> R.string.exit_probe_unknown
                })
                val quality = getString(when {
                    info.score == null -> R.string.exit_probe_quality_unknown
                    info.score >= 80 -> R.string.exit_probe_quality_good
                    info.score >= 50 -> R.string.exit_probe_quality_normal
                    else -> R.string.exit_probe_quality_risky
                })
                val address = listOfNotNull(info.country, info.ip).joinToString(" ")
                val org = info.organization ?: getString(R.string.exit_probe_org_unknown)
                val label = when (source) {
                    ExitSource.SIGMA -> null
                    ExitSource.SYSTEM -> getString(R.string.path_system)
                    ExitSource.SYSTEM_VPN -> getString(R.string.path_system_vpn)
                    ExitSource.PROXY -> getString(R.string.path_system_proxy)
                    ExitSource.VPN_PROXY -> getString(R.string.path_system_both)
                }
                val scope = if (label == null) getString(R.string.exit_probe_scope_vpn)
                    else getString(R.string.path_observed, label)
                details = listOf(scope, address, "$type · $quality", org).joinToString("\n")
                dashboard.setExitProbe(
                    info.ip,
                    country = info.country, routeLabel = label,
                    type = type, quality = quality, organization = org, score = info.score,
                )
            }
        }
    }
}

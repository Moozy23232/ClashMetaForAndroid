package com.github.kr328.clash.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Process
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.StatusClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
    memory: ExitRefresh.Memory<Observation> = processMemory,
    private val running: () -> Boolean,
) {
    private val context = dashboard.context
    private val connections = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var details: String? = null
    private val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    data class Observation(val running: Boolean, val result: ExitIpProbe.Result)

    companion object {
        private val processMemory = ExitRefresh.Memory<Observation>()
    }

    private val observeSystem = identify == null
    val refresh: ExitRefresh<Observation> = ExitRefresh(
        scope, { supported && dashboard.exitVisible && store.automaticExitCheck },
        identify ?: ::route, { key -> if (lookup != null) lookup() else query(key) }, memory, ::render,
    )
    private var foreground = false
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val networkEvents = ExitNetworkEvents()
    private var checkedNetwork: ExitNetwork? = null

    init {
        dashboard.onExitVisibilityChanged = { setForeground(foreground) }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        val visible = active && dashboard.exitVisible
        observeNetwork(visible && store.automaticExitCheck)
        if (!dashboard.exitVisible || !store.automaticExitCheck) refresh.clear()
        if (visible) refresh.start() else refresh.stop()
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
            proxy = !vpn && connections?.defaultProxy != null,
            bound = !vpn && connections?.boundNetworkForProcess != null,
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
            val old = callback ?: return
            callback = null
            networkEvents.update(null)
            runCatching { manager.unregisterNetworkCallback(old) }
            return
        }
        if (callback != null) return
        networkEvents.update(runCatching { currentPath() }.getOrNull())
        val observer = object : ConnectivityManager.NetworkCallback() {
            private fun changed() {
                val sender = this
                scope.launch(Dispatchers.Main.immediate) {
                    if (callback !== sender || !foreground) return@launch
                    val current = runCatching { currentPath() }.getOrNull()
                    if (networkEvents.update(current)) refresh.networkChanged()
                }
            }

            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = changed()
        }
        callback = observer
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) manager.registerDefaultNetworkCallback(observer)
            else manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), observer)
        }.onFailure { callback = null }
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
        return current.check(running(), status.running, status.vpnReady, status.startedAt, status.revision)
    }

    private suspend fun query(key: ExitRoute): Observation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val active = connections?.activeNetwork ?: return null
        if (active.networkHandle != key.network || dashboard.pendingPowerTarget != null) return null
        val vpn = key.session != null
        val network = path(active, connections.getNetworkCapabilities(active) ?: return null)
        // Recheck the public network properties before opening the connection. Register
        // this sample only at dispatch, so post-request validation cannot eat a new event.
        if (network != checkedNetwork || running() != vpn) return null
        networkEvents.update(network)
        return Observation(vpn, ExitIpProbe.query(active.takeIf { vpn }))
    }

    fun tap() {
        if (supported && dashboard.exitVisible && store.automaticExitCheck) refresh.manual() else showDetails()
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
        dialog.setMessage(listOfNotNull(
            if (refresh.restored) context.getString(R.string.probe_last_result) else null,
            details,
            context.getString(R.string.exit_probe_notice),
            context.getString(R.string.exit_probe_auto_notice),
            context.getString(R.string.exit_probe_estimate),
        ).joinToString("\n\n"))
            .setPositiveButton(if (enabled) R.string.exit_probe_disable else R.string.exit_probe_enable) { _, _ ->
                store.automaticExitCheck = !enabled
                observeNetwork(!enabled && foreground && dashboard.exitVisible)
                if (enabled) refresh.clear() else refresh.manual()
            }
            .setNeutralButton(if (enabled) R.string.exit_probe_refresh else R.string.exit_probe_once) { _, _ ->
                refresh.manual()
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
                dashboard.setExitProbe(getString(R.string.path_unconfirmed))
            }
            is ExitRefresh.State.Failed -> {
                details = getString(state.problem.messageId)
                dashboard.setExitProbe(getString(R.string.exit_probe_failed))
            }
            is ExitRefresh.State.Success -> {
                val (viaVpn, info) = state.result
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
                val scope = getString(if (viaVpn) R.string.exit_probe_scope_vpn else R.string.exit_probe_scope_system)
                details = listOf(scope, address, "$type · $quality", org).joinToString("\n")
                dashboard.setExitProbe(
                    info.ip,
                    country = info.country,
                    type = type, quality = quality, organization = org, score = info.score,
                )
            }
        }
    }
}

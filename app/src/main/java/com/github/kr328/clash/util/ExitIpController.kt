package com.github.kr328.clash.util

import android.content.Context
import android.net.ConnectivityManager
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
    private var lastPath: Path? = null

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

    private data class Path(val network: Long, val transports: Int, val underlying: List<Long>)

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun path(network: Network, caps: NetworkCapabilities): Path {
        var flags = 0
        for (type in NetworkCapabilities.TRANSPORT_CELLULAR..NetworkCapabilities.TRANSPORT_VPN) {
            if (caps.hasTransport(type)) flags = flags or (1 shl type)
        }
        val underlying = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            caps.underlyingNetworks.orEmpty().map { it.networkHandle }.sorted() else emptyList()
        return Path(network.networkHandle, flags, underlying)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun currentPath(): Path? {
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
            lastPath = null
            runCatching { manager.unregisterNetworkCallback(old) }
            return
        }
        if (callback != null) return
        lastPath = runCatching { currentPath() }.getOrNull()
        val observer = object : ConnectivityManager.NetworkCallback() {
            private fun changed() {
                val sender = this
                scope.launch(Dispatchers.Main.immediate) {
                    if (callback !== sender || !foreground) return@launch
                    val current = runCatching { currentPath() }.getOrNull()
                    if (current == lastPath) return@launch
                    lastPath = current
                    refresh.routeChanged()
                }
            }

            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
        }
        callback = observer
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) manager.registerDefaultNetworkCallback(observer)
            else manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), observer)
        }.onFailure { callback = null }
    }

    private suspend fun route(): ExitRoute? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || dashboard.pendingPowerTarget != null) return null
        val status = withContext(Dispatchers.IO) { statusClient.runtimeStatus() } ?: return null
        if (status.running && (status.startedAt == null || !status.profileReady || status.revision < 0)) return null
        val network = connections?.activeNetwork ?: return null
        val caps = connections.getNetworkCapabilities(network) ?: return null
        if (dashboard.pendingPowerTarget != null) return null
        val direct = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            connections.defaultProxy == null && connections.boundNetworkForProcess == null
        val ownerMatches = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || caps.ownerUid == Process.myUid()
        if (!ExitIpProbe.routeAllowed(
                running(), status.running, status.vpnReady,
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN), ownerMatches, direct
            )
        ) return null
        val path = path(network, caps)
        return ExitRoute(path.network, status.startedAt, status.revision,
            path.transports, path.underlying)
    }

    private suspend fun query(key: ExitRoute): Observation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val active = connections?.activeNetwork ?: return null
        if (active.networkHandle != key.network || dashboard.pendingPowerTarget != null) return null
        val vpn = key.session != null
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
            }))
            ExitRefresh.State.Checking -> dashboard.setExitProbe(getString(R.string.exit_probe_checking), checking = true)
            ExitRefresh.State.Unavailable -> dashboard.setExitProbe(getString(R.string.exit_probe_unavailable))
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

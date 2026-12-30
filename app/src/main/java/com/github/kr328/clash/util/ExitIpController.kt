package com.github.kr328.clash.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.StatusClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Checks the app's effective network, never a nominated node or an underlying interface. */
internal class ExitIpController(
    scope: CoroutineScope,
    private val dashboard: MainDesign,
    private val store: UiStore,
    private val statusClient: StatusClient,
    lookup: (suspend () -> Observation?)? = null,
    private val running: () -> Boolean,
) {
    private val context = dashboard.context
    private val connections = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var details: String? = null
    private val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    private data class Route(val running: Boolean, val network: Network, val startedAt: Long?)
    data class Observation(val running: Boolean, val result: ExitIpProbe.Result)

    val refresh = ExitRefresh(scope, { supported && dashboard.exitVisible && store.automaticExitCheck },
        lookup ?: ::lookup, ::render)
    private var foreground = false

    init {
        // Cancel immediately on commit even while MainActivity is waiting on another request.
        dashboard.onExitVisibilityChanged = { setForeground(foreground) }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        if (active && dashboard.exitVisible) refresh.start() else refresh.stop()
    }

    private suspend fun route(): Route? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || dashboard.pendingPowerTarget != null) return null
        val status = withContext(Dispatchers.IO) { statusClient.runtimeStatus() } ?: return null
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
        return Route(status.running, network, status.startedAt)
    }

    private suspend fun lookup(): Observation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val before = route() ?: return null
        val result = ExitIpProbe.query(before.network.takeIf { before.running })
        if (before != route()) return null
        return Observation(before.running, result)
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
            details,
            context.getString(R.string.exit_probe_notice),
            context.getString(R.string.exit_probe_auto_notice),
            context.getString(R.string.exit_probe_estimate),
        ).joinToString("\n\n"))
            .setPositiveButton(if (enabled) R.string.exit_probe_disable else R.string.exit_probe_enable) { _, _ ->
                store.automaticExitCheck = !enabled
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
            ExitRefresh.State.Failed -> dashboard.setExitProbe(getString(R.string.exit_probe_failed))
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

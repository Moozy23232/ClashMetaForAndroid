package com.github.kr328.clash.util

import java.security.MessageDigest

/** No address, package name, proxy endpoint or profile data is retained. */
internal sealed interface ExitPath

internal enum class ExitSource { SIGMA, SYSTEM, SYSTEM_VPN, PROXY, VPN_PROXY }

/** Compare effective settings in memory without retaining or logging proxy/PAC addresses. */
internal class ExitProxy(host: String?, port: Int, pac: String?, exclusions: List<String>) {
    private val fingerprint = MessageDigest.getInstance("SHA-256").digest(
        listOf(host.orEmpty(), port.toString(), pac.orEmpty()).plus(exclusions)
            .joinToString("\u0000").toByteArray()
    )
    val configured = !pac.isNullOrEmpty() || (!host.isNullOrBlank() && port in 1..65535)

    override fun equals(other: Any?) = other is ExitProxy && fingerprint.contentEquals(other.fingerprint)
    override fun hashCode() = fingerprint.contentHashCode()
}

internal data class ExitRoute(
    val network: Long,
    val session: Long?,
    val revision: Long,
    val transports: Int = 0,
    val systemVpn: Boolean = false,
    val proxy: ExitProxy? = null,
) : ExitPath {
    val source: ExitSource get() = when {
        session != null -> ExitSource.SIGMA
        systemVpn && proxy != null -> ExitSource.VPN_PROXY
        systemVpn -> ExitSource.SYSTEM_VPN
        proxy != null -> ExitSource.PROXY
        else -> ExitSource.SYSTEM
    }

    // The stopped path always leaves network and proxy selection to Android.
    fun <T> networkToPin(active: T): T? = active.takeIf { session != null }
}

internal enum class ExitBlock(val transient: Boolean) : ExitPath {
    SERVICE(true), DEFAULT(false), CAPABILITIES(true), RELEASING(true),
    OTHER_VPN(false), PROXY(true), BOUND(false), CHANGED(false)
}

/** Only properties that affect the route guard or the cache key can trigger a recheck. */
internal data class ExitNetwork(
    val handle: Long,
    val transports: Int,
    val internet: Boolean,
    val notVpn: Boolean,
    val vpn: Boolean,
    val owner: Owner,
    val proxy: ExitProxy?,
    val bound: Boolean,
) {
    enum class Owner { OURS, OTHER, UNKNOWN, LEGACY }

    fun check(
        running: Boolean, service: Boolean, ready: Boolean, session: Long?, revision: Long,
        lastSigmaVpn: Long? = null,
    ): ExitPath {
        if (running != service) return ExitBlock.SERVICE
        if (running && vpn && owner == Owner.OTHER) return ExitBlock.OTHER_VPN
        if (!running) {
            // A stop broadcast can precede TUN closure. Even a redacted owner must not
            // turn our last known tunnel into a newly confirmed system exit.
            if (ready || (vpn && (owner == Owner.OURS || handle == lastSigmaVpn)))
                return ExitBlock.RELEASING
            if (bound) return ExitBlock.BOUND
            if (proxy?.configured == false) return ExitBlock.PROXY
        }
        if (!ExitIpProbe.routeAllowed(running, service, ready, vpn,
                owner == Owner.OURS || (running && owner == Owner.LEGACY),
                confirmedSystem = internet && (vpn || notVpn))) {
            return if (running && !ready) ExitBlock.SERVICE else ExitBlock.CAPABILITIES
        }
        if (running && (session == null || revision < 0)) return ExitBlock.SERVICE
        return ExitRoute(handle, if (running) session else null, revision, transports,
            systemVpn = !running && vpn, proxy = if (running) null else proxy)
    }
}

/** Coalesce late or duplicate callbacks against the path sampled before the request. */
internal class ExitNetworkEvents {
    private var last: ExitNetwork? = null

    fun update(network: ExitNetwork?): Boolean {
        if (last == network) return false
        last = network
        return true
    }
}

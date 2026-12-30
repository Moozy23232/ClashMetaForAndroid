package com.github.kr328.clash.util

/** No address, package name, proxy endpoint or profile data is retained. */
internal sealed interface ExitPath

internal data class ExitRoute(
    val network: Long,
    val session: Long?,
    val revision: Long,
    val transports: Int = 0,
) : ExitPath

internal enum class ExitBlock(val transient: Boolean) : ExitPath {
    SERVICE(true), DEFAULT(false), CAPABILITIES(true), RELEASING(true),
    OTHER_VPN(false), PROXY(false), BOUND(false), CHANGED(false)
}

/** Only properties that affect the route guard or the cache key can trigger a recheck. */
internal data class ExitNetwork(
    val handle: Long,
    val transports: Int,
    val internet: Boolean,
    val notVpn: Boolean,
    val vpn: Boolean,
    val owner: Owner,
    val proxy: Boolean,
    val bound: Boolean,
) {
    enum class Owner { OURS, OTHER, UNKNOWN, LEGACY }

    fun check(running: Boolean, service: Boolean, ready: Boolean, session: Long?, revision: Long): ExitPath {
        if (running != service) return ExitBlock.SERVICE
        if (vpn && owner == Owner.OTHER) return ExitBlock.OTHER_VPN
        if (!running) {
            if (vpn || ready) return ExitBlock.RELEASING
            if (proxy) return ExitBlock.PROXY
            if (bound) return ExitBlock.BOUND
        }
        val direct = notVpn && internet && !proxy && !bound
        if (!ExitIpProbe.routeAllowed(running, service, ready, vpn,
                owner == Owner.OURS || owner == Owner.LEGACY, direct)) {
            return if (running && !ready) ExitBlock.SERVICE else ExitBlock.CAPABILITIES
        }
        if (running && (session == null || revision < 0)) return ExitBlock.SERVICE
        return ExitRoute(handle, if (running) session else null, revision, transports)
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

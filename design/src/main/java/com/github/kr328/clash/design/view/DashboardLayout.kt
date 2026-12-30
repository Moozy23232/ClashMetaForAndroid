package com.github.kr328.clash.design.view

import com.github.kr328.clash.design.R

/** Stable storage identifiers. Never persist view positions or translated titles. */
enum class DashboardWidget(val key: String, val label: Int, val icon: Int) {
    Status("status", R.string.dash_status, R.drawable.ic_dash_power),
    Speed("speed", R.string.dash_network_speed, R.drawable.ic_baseline_swap_vert),
    Outbound("outbound", R.string.dash_outbound, R.drawable.ic_baseline_swap_vertical_circle),
    Profile("profile", R.string.dash_profile_card, R.drawable.ic_dash_profile_doc),
    Groups("groups", R.string.dash_proxy_groups, R.drawable.ic_dash_groups),
    Vpn("vpn", R.string.widget_vpn, R.drawable.ic_baseline_vpn_lock),
    Service("service", R.string.widget_service, R.drawable.ic_baseline_dns),
    LocalIp("local", R.string.widget_local, R.drawable.ic_dash_nav_proxy),
    Memory("memory", R.string.widget_memory, R.drawable.ic_dash_dashboard),
    Traffic("traffic", R.string.widget_traffic, R.drawable.ic_dash_arrow_down),
}

internal data class DashboardLayout(
    val cards: List<DashboardWidget> = defaults,
    val showExit: Boolean = true,
    val showDuration: Boolean = true,
) {
    fun add(card: DashboardWidget) = if (card in cards) this else copy(cards = cards + card)

    fun remove(card: DashboardWidget) =
        if (card == DashboardWidget.Status) this else copy(cards = cards - card)

    fun move(from: Int, to: Int): DashboardLayout {
        if (from !in cards.indices || to !in cards.indices || from == to) return this
        return copy(cards = cards.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun encode() = cards.joinToString(",") { it.key } + "|$showExit|$showDuration"

    companion object {
        val defaults = listOf(DashboardWidget.Status, DashboardWidget.Speed, DashboardWidget.Outbound,
            DashboardWidget.Profile, DashboardWidget.Groups)

        fun decode(value: String): DashboardLayout {
            val parts = value.split('|')
            if (parts.size != 3) return DashboardLayout()
            val cards = parts[0].split(',').mapNotNull { key ->
                DashboardWidget.entries.find { it.key == key }
            }.distinct()
            if (DashboardWidget.Status !in cards) return DashboardLayout()
            return DashboardLayout(cards, parts[1] != "false", parts[2] != "false")
        }
    }
}

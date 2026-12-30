package com.github.kr328.clash.design.view

import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.model.ProxyQuery

/** File counts are deliberately distinct from effective runtime data. No URL or secret leaves Profile. */
data class QuickProfile(
    val name: String, val type: String, val updated: String?, val expiry: String?,
    val usage: String?, val progress: Int?, val canUpdate: Boolean,
    val groups: Int?, val proxies: Int?, val rules: Int?, val providers: Int?,
)

data class QuickGroup(
    val name: String, val current: String, val selectable: Boolean, val nodes: List<Proxy>,
) {
    fun search(query: String): List<Proxy> {
        val filter = ProxyQuery(query)
        return if (filter.isEmpty) nodes else nodes.filter(filter::matches)
    }
}

sealed interface GroupAction {
    data object Load : GroupAction
    data class Select(val node: String) : GroupAction
    data class Test(val node: String? = null) : GroupAction
}

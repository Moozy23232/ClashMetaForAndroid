package com.github.kr328.clash.design.view

import com.github.kr328.clash.core.model.Proxy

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
        val term = query.trim()
        if (term.isEmpty()) return nodes
        return nodes.filter {
            it.name.contains(term, ignoreCase = true) || it.title.contains(term, ignoreCase = true) ||
                it.subtitle.contains(term, ignoreCase = true)
        }
    }
}

sealed interface GroupAction {
    data object Load : GroupAction
    data class Select(val node: String) : GroupAction
    data class Test(val node: String? = null) : GroupAction
}

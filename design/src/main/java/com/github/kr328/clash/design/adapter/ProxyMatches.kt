package com.github.kr328.clash.design.adapter

import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState

/** Original group indices are the only identities passed back to MainActivity. */
internal data class ProxyMatches(
    val index: Int,
    val name: String,
    val parent: ProxyState,
    val selectable: Boolean,
    val nodes: List<ProxyViewState>,
)

/** Same topology, same parent and same column settings. Keep unchanged holders in place. */
internal inline fun ProxyAdapter.updateMatches(
    next: ProxyMatches,
    changed: (start: Int, count: Int) -> Unit,
) {
    val old = states
    if (old === next.nodes) return
    check(old.size == next.nodes.size)
    states = next.nodes
    var start = 0
    var end = old.size
    while (start < end && old[start] === states[start]) start++
    while (end > start && old[end - 1] === states[end - 1]) end--
    if (end > start) changed(start, end - start)
}

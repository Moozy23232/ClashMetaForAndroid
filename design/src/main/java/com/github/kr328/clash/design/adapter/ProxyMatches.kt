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

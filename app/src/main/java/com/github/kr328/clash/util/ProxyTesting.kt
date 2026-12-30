package com.github.kr328.clash.util

import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.ui.ToastDuration
import kotlinx.coroutines.CancellationException

/** A completed group request is not evidence that any particular member was tested. */
internal suspend fun checkDelay(group: String, node: String?): NetworkProblem? = withClash {
    if (node == null) {
        healthCheck(group)
        null
    } else NetworkProblem.fromCheck(healthCheckNode(group, node))
}

internal suspend fun ProxyDesign.performDelayTest(
    request: ProxyDesign.Request.UrlTest,
    group: String,
    state: ProxyState,
    links: Map<String, ProxyState>,
    store: UiStore,
    current: () -> Boolean,
) = runDelayTest(request.index, request.node) {
    if (!current()) return@runDelayTest
    val problem = try {
        val result = checkDelay(group, request.node)
        if (!current()) return@runDelayTest
        val snapshot = withClash { queryProxyGroup(group, store.proxySort) }
        if (!current()) return@runDelayTest
        // A late check must not undo a newer manual selection.
        if (snapshot.type != "Selector") state.now = snapshot.now
        updateGroup(request.index, snapshot.proxies, snapshot.type == "Selector", state, links)
        result
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        NetworkProblem.UNAVAILABLE
    }
    if (problem != null && current() && root.isShown) showToast(problem.messageId, ToastDuration.Short)
}

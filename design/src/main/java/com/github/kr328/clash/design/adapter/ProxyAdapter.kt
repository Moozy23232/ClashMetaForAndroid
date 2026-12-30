package com.github.kr328.clash.design.adapter

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyAdapter(
    private val config: ProxyViewConfig,
    private val clicked: (String) -> Unit,
    private val delayClicked: (String) -> Unit = {},
) : RecyclerView.Adapter<ProxyAdapter.Holder>() {
    class Holder(val view: ProxyView) : RecyclerView.ViewHolder(view)

    var selectable: Boolean = false
    var states: List<ProxyViewState> = emptyList()

    private var version = 0L
    private var selection: String? = null
    private var owner: ProxyState? = null
    private var columns = 0

    // Only a column change invalidates every cell's geometry. An item-range change
    // makes RecyclerView animate old coordinates into the reflowed grid, briefly
    // stacking several cards over the same label. Keep ordinary row updates granular.
    internal fun updateColumns() {
        if (columns == config.proxyLine) return
        columns = config.proxyLine
        if (hasObservers() && itemCount > 0) notifyDataSetChanged()
    }

    // Shared by the standalone page grid and each section in the vertical list. The worker
    // only compares immutable node fields and owner identities, never animated view state.
    internal suspend fun replace(
        proxies: List<Proxy>, canSelect: Boolean, parent: ProxyState, links: Map<String, ProxyState>,
        beforeCommit: () -> Unit = {},
        publish: (oldSize: Int, first: Int, count: Int, selectionChanged: Boolean) -> Unit,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val ticket = ++version
        val previous = states
        val oldName = selection
        val name = parent.now
        val common = minOf(previous.size, proxies.size)
        var first = common
        var end = 0
        val next = withContext(Dispatchers.Default) {
            var result = if (proxies.size == previous.size) null else ArrayList<ProxyViewState>(proxies.size)
            proxies.forEachIndexed { index, proxy ->
                val link = if (proxy.isGroup) links[proxy.name] else null
                val old = previous.getOrNull(index)
                val same = old != null && old.matches(proxy, parent, link)
                if (!same && result == null) {
                    result = ArrayList<ProxyViewState>(proxies.size).apply {
                        for (i in 0 until index) add(previous[i])
                    }
                }
                result?.add(if (same) checkNotNull(old) else ProxyViewState(config, proxy, parent, link))
                if (index < common && (!same || (oldName != name &&
                    (proxy.name == oldName || proxy.name == name)))) {
                    first = minOf(first, index)
                    end = index + 1
                }
            }
            result ?: previous
        }
        if (ticket != version) return@withContext false
        // Also handle a config change before the first local layout or a replacement.
        val all = selectable != canSelect || owner !== parent || columns != config.proxyLine
        val selected = owner !== parent || oldName != parent.now
        if (all || name != parent.now) {
            first = 0
            end = common
        }
        if (!all && !selected && next === previous) return@withContext false
        beforeCommit()
        states = next
        owner = parent
        columns = config.proxyLine
        selection = parent.now
        selectable = canSelect
        publish(previous.size, first, (end - first).coerceAtLeast(0), selected)
        true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ProxyView(config.context, config))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val current = states[position]

        holder.view.apply {
            state = current

            setOnClickListener {
                clicked(current.proxy.name)
            }

            onDelayClick = {
                delayClicked(current.proxy.name)
            }

            val isSelector = selectable

            isFocusable = isSelector
            isClickable = isSelector

            current.update(true)

            // No per-item fade/translation on scroll. Press and selected
            // state animations remain; recycled holders stay fully visible.
            invalidate()
        }
    }

    override fun getItemCount(): Int {
        return states.size
    }
}

package com.github.kr328.clash.design.adapter

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.component.ProxyGroupDecoration
import com.github.kr328.clash.design.component.ProxyGroupHeader
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One virtualized grid across all groups; no nested lists or per-node blur. */
class GroupedProxyAdapter(
    private val config: ProxyViewConfig,
    private val names: List<String>,
    initialGroup: Int,
    private val select: (Int, String) -> Unit,
    private val testNode: (Int, String) -> Unit,
    private val testGroup: (Int) -> Unit,
    private val locate: (Int) -> Unit,
    private val collapsedChanged: () -> Unit,
    private val filtered: Boolean = false,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class Header(val view: ProxyGroupHeader) : RecyclerView.ViewHolder(view)
    private val surface = ProxyGroupDecoration(config, this)
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recyclerView.addItemDecoration(surface)
        recyclerView.addOnLayoutChangeListener(surface)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recyclerView.removeOnLayoutChangeListener(surface)
        recyclerView.removeItemDecoration(surface)
    }

    private val adapters = names.mapIndexed { index, _ ->
        ProxyAdapter(config, { select(index, it) }, { testNode(index, it) })
    }
    private val collapsed = BooleanArray(names.size) { !filtered && it != initialGroup }
    private val parents = Array<ProxyState?>(names.size) { null }
    private val testing = BooleanArray(names.size)
    private val starts = IntArray(names.size + 1)

    init { rebuildStarts() }

    private fun rebuildStarts() {
        for (i in names.indices) starts[i+1] = starts[i] + 1 + if (collapsed[i]) 0 else adapters[i].itemCount
    }

    internal fun source(group: Int) = adapters[group]

    /** Bind a search projection. The main list's scroll and expansion state remain untouched. */
    internal fun setMatches(rows: List<ProxyMatches>) {
        check(filtered && rows.size == names.size)
        rows.forEachIndexed { group, row ->
            parents[group] = row.parent
            adapters[group].states = row.nodes
            adapters[group].selectable = row.selectable
        }
        rebuildStarts()
        notifyDataSetChanged()
    }

    fun headerPosition(group: Int) = starts[group]
    fun groupAt(position: Int): Int {
        if (position !in 0 until itemCount) return -1
        val found = starts.binarySearch(position)
        return if (found >= 0) found else -found - 2
    }
    fun isHeader(position: Int): Boolean {
        val group = groupAt(position)
        return group >= 0 && starts[group] == position
    }

    override fun getItemCount() = starts.last()
    override fun getItemViewType(position: Int) = if (isHeader(position)) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == 0) Header(ProxyGroupHeader(config.context))
        else adapters.first().onCreateViewHolder(parent, 0)

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val group = groupAt(position)
        if (holder is Header) bindHeader(holder.view, group)
        else adapters[group].onBindViewHolder(holder as ProxyAdapter.Holder, position - starts[group] - 1)
    }

    fun bindHeader(view: ProxyGroupHeader, group: Int) {
        view.showActions(locateVisible = !filtered || adapters[group].states.any { it.proxy.name == parents[group]?.now },
            testVisible = !filtered)
        view.bind(names[group], parents[group]?.now.orEmpty(), collapsed[group], testing[group],
            { toggle(group) }, { locate(group) }, { testGroup(group) },
            hasRows = !collapsed[group] && adapters[group].itemCount > 0)
    }

    fun toggle(group: Int) {
        val oldCount = if (collapsed[group]) 0 else adapters[group].itemCount
        collapsed[group] = !collapsed[group]
        rebuildStarts()
        val start = starts[group]
        if (collapsed[group]) notifyItemRangeRemoved(start + 1, oldCount)
        else notifyItemRangeInserted(start + 1, adapters[group].itemCount)
        notifyItemChanged(start)
        collapsedChanged()
    }

    fun selectedPosition(group: Int): Int {
        if (collapsed[group]) toggle(group)
        val index = adapters[group].states.indexOfFirst { it.proxy.name == parents[group]?.now }
        return if (index >= 0) starts[group] + 1 + index else starts[group]
    }

    fun isTesting(group: Int) = testing.getOrElse(group) { false }
    fun setTesting(group: Int, value: Boolean) {
        if (group !in names.indices || testing[group] == value) return
        testing[group] = value
        notifyItemChanged(starts[group])
    }

    suspend fun updateGroup(
        group: Int, proxies: List<Proxy>, selectable: Boolean,
        parent: ProxyState, links: Map<String, ProxyState>
    ) {
        val newStates = withContext(Dispatchers.Default) {
            proxies.map { ProxyViewState(config, it, parent, if (it.isGroup) links[it.name] else null) }
        }
        withContext(Dispatchers.Main) {
            val adapter = adapters[group]
            val oldCount = adapter.itemCount
            parents[group] = parent
            adapter.selectable = selectable
            adapter.states = newStates
            testing[group] = false
            rebuildStarts()
            val start = starts[group]
            notifyItemChanged(start)
            if (!collapsed[group]) {
                val common = minOf(oldCount, newStates.size)
                notifyItemRangeChanged(start + 1, common)
                if (oldCount > common) notifyItemRangeRemoved(start + 1 + common, oldCount - common)
                if (newStates.size > common) notifyItemRangeInserted(start + 1 + common, newStates.size - common)
            }
        }
    }

    fun markNodeTesting(group: Int, name: String) = adapters[group].markNodeTesting(name)
}

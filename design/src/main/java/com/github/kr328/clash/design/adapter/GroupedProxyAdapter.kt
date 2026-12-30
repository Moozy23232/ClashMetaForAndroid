package com.github.kr328.clash.design.adapter

import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.component.ProxyGroupDecoration
import com.github.kr328.clash.design.component.ProxyGroupHeader
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.util.invalidateChildren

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
    private var list: RecyclerView? = null
    private var pinned: ProxyGroupHeader? = null
    private var pinnedGroup = -1
    internal var unfold: ProxyUnfold? = null
        private set

    private val scrolling = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) settle()
        }
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = settle()
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        list = recyclerView
        recyclerView.addOnScrollListener(scrolling)
        recyclerView.addOnAttachStateChangeListener(attachment)
        recyclerView.addItemDecoration(surface)
        recyclerView.addOnLayoutChangeListener(surface)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        list = null
        pinned = null
        pinnedGroup = -1
        settle()
        recyclerView.removeOnScrollListener(scrolling)
        recyclerView.removeOnAttachStateChangeListener(attachment)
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
        val motion = unfold
        for (i in names.indices) starts[i + 1] = starts[i] + 1 + when {
            motion?.group == i -> motion.count
            collapsed[i] -> 0
            else -> adapters[i].itemCount
        }
    }

    internal fun source(group: Int) = adapters[group]

    /** Bind a search projection. The main list's scroll and expansion state remain untouched. */
    internal fun setMatches(rows: List<ProxyMatches>, incremental: Boolean) {
        check(filtered && rows.size == names.size)
        if (incremental && unfold == null) {
            rows.forEachIndexed { group, row ->
                adapters[group].updateMatches(row) { start, count ->
                    if (!collapsed[group]) notifyItemRangeChanged(starts[group] + 1 + start, count)
                }
            }
            return
        }
        settle()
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
        else {
            val offset = unfold?.takeIf { it.group == group }?.first ?: 0
            val node = holder as ProxyAdapter.Holder
            node.view.hiddenTop = 0
            adapters[group].onBindViewHolder(node, offset + position - starts[group] - 1)
        }
    }

    fun bindHeader(view: ProxyGroupHeader, group: Int) {
        if (view.pinned) {
            pinned = view
            pinnedGroup = group
        }
        view.showActions(locateVisible = !filtered || adapters[group].states.any { it.proxy.name == parents[group]?.now },
            testVisible = !filtered)
        view.bind(names[group], parents[group]?.now.orEmpty(), collapsed[group], testing[group],
            { toggle(group) }, { locate(group) }, { testGroup(group) },
            hasRows = starts[group + 1] > starts[group] + 1, unfolding = unfold?.group == group)
        unfold?.takeIf { it.group == group }?.let { view.turn(it.progress) }
    }

    private fun window(group: Int, view: RecyclerView): ProxyUnfold? {
        val grid = view.layoutManager as? GridLayoutManager ?: return null
        if (!view.isShown || !view.isLaidOut || view.height == 0 || adapters[group].itemCount == 0 ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) ||
            Settings.Global.getFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        ) return null
        val header = grid.findViewByPosition(starts[group]) ?: pinned?.takeIf { pinnedGroup == group }
            ?: return null
        val columns = grid.spanCount / config.spanSize(view.width - view.paddingLeft - view.paddingRight)
        val height = config.rowHeight
        val top = if (header === pinned) 0 else (header.top - view.paddingTop).coerceAtLeast(0)
        var first = 0
        var clipped = 0
        // When the real header has scrolled away, fold the rows currently
        // underneath its sticky copy, without flashing the first proxies.
        if (!collapsed[group] && (header === pinned || header.top < view.paddingTop)) {
            val line = view.paddingTop + header.height
            for (i in 0 until view.childCount) {
                val row = view.getChildAt(i)
                val position = view.getChildAdapterPosition(row)
                if (position <= starts[group] || position >= starts[group + 1] || row.bottom <= line) continue
                first = (position - starts[group] - 1) / columns * columns
                clipped = (line - row.top).coerceIn(0, height - 1)
                break
            }
        }
        val count = minOf(adapters[group].itemCount - first, (view.height / height + 1) * columns)
        return ProxyUnfold(group, first, count, columns, height, clipped, top, header.height, collapsed[group])
    }

    internal fun settle() {
        val motion = unfold ?: return
        motion.stop()
        unfold = null
        rebuildStarts()
        val view = list ?: return
        val group = motion.group
        val grid = view.layoutManager as? GridLayoutManager
        if (!collapsed[group] && (motion.first != 0 || motion.clipped != 0)) {
            grid?.scrollToPositionWithOffset(starts[group] + 1 + motion.first, motion.headerHeight - motion.clipped)
        } else {
            grid?.scrollToPositionWithOffset(starts[group], motion.headerTop)
        }
        if (pinnedGroup == group) pinned?.turn(if (collapsed[group]) 0f else 1f)
        notifyDataSetChanged()
        collapsedChanged()
    }

    internal fun updateColumns() {
        settle()
        adapters.forEach { it.updateColumns() }
        list?.invalidateItemDecorations()
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    fun toggle(group: Int) {
        if (group !in names.indices) return
        if (unfold?.group != group) settle()
        val view = list
        val motion = unfold ?: view?.let { window(group, it) }
        if (view == null || motion == null) {
            toggleNow(group)
            return
        }
        view.stopScroll()
        collapsed[group] = !collapsed[group]
        if (unfold == null) {
            unfold = motion
            rebuildStarts()
            (view.layoutManager as GridLayoutManager).scrollToPositionWithOffset(starts[group], motion.headerTop)
            notifyDataSetChanged()
        } else notifyItemChanged(starts[group])
        collapsedChanged()
        motion.move(!collapsed[group], {
            val header = view.layoutManager?.findViewByPosition(starts[group]) as? ProxyGroupHeader
            header?.turn(motion.progress)
            if (pinnedGroup == group) pinned?.turn(motion.progress)
            view.invalidateItemDecorations()
        }, ::settle)
    }

    private fun toggleNow(group: Int) {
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
        settle()
        if (collapsed[group]) toggleNow(group)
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
    ): Boolean {
        val adapter = adapters[group]
        return adapter.replace(proxies, selectable, parent, links,
            beforeCommit = { if (unfold?.group == group) settle() }
        ) { oldCount, first, count, selected ->
            parents[group] = parent
            val size = adapter.itemCount
            if (size != oldCount) rebuildStarts()
            val start = starts[group]
            if (selected || (size == 0) != (oldCount == 0)) notifyItemChanged(start)
            if (!collapsed[group]) {
                if (count > 0) notifyItemRangeChanged(start + 1 + first, count)
                if (oldCount > size) notifyItemRangeRemoved(start + 1 + size, oldCount - size)
                if (size > oldCount) notifyItemRangeInserted(start + 1 + oldCount, size - oldCount)
                // The shared surface gives only the final grid row a bottom inset.
                if (size != oldCount) list?.invalidateItemDecorations()
            }
            // Other visible groups may contain a link to this selector.
            if (selected) list?.invalidateChildren()
        }
    }
}

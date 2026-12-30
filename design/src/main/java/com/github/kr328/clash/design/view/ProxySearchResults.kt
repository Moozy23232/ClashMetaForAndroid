package com.github.kr328.clash.design.view

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.GroupedProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyMatches
import com.github.kr328.clash.design.adapter.SlidingPageAdapter
import com.github.kr328.clash.design.adapter.updateMatches
import com.github.kr328.clash.design.component.ProxyPageFactory
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.model.ProxyQuery
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Temporary projection of the page's existing states. No profile reads or core calls while typing. */
class ProxySearchResults(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private lateinit var scope: CoroutineScope
    private lateinit var worker: CoroutineDispatcher
    private lateinit var config: ProxyViewConfig
    private lateinit var sources: Array<ProxyMatches?>
    private lateinit var select: (Int, String) -> Unit
    private lateinit var test: (Int, String) -> Unit
    private lateinit var originalGroup: () -> Int
    private lateinit var visibilityChanged: (Boolean) -> Unit
    private var grouped = false
    private var query = ProxyQuery("")
    private var filtering: Job? = null
    private var shown = emptyList<ProxyMatches>()
    private var pages: Pages? = null
    private var pager: ViewPager2? = null
    private var tabs: TabLayout? = null
    private var groups: GroupedProxyAdapter? = null
    private var grid: GridLayoutManager? = null
    private var active = -1
    private var pendingReset = false

    // A source snapshot is replaced by source() on every accepted reload. Query matches
    // depend only on immutable proxy fields. Selection and timing have separate redraws.
    private class Projection(val source: ProxyMatches, val match: ProxyMatches?)
    private var projection = emptyArray<Projection?>()
    private var selections = emptyList<String?>()
    private var columns = 0

    init {
        orientation = VERTICAL
        visibility = GONE
    }

    internal fun bind(
        scope: CoroutineScope, config: ProxyViewConfig, count: Int, grouped: Boolean,
        originalGroup: () -> Int, select: (Int, String) -> Unit, test: (Int, String) -> Unit,
        worker: CoroutineDispatcher = Dispatchers.Default, changed: (Boolean) -> Unit,
    ) {
        this.scope = scope
        this.worker = worker
        this.config = config
        this.sources = arrayOfNulls(count)
        this.grouped = grouped
        this.originalGroup = originalGroup
        this.select = select
        this.test = test
        visibilityChanged = changed
    }

    internal fun source(index: Int, name: String, parent: ProxyState, source: ProxyAdapter) {
        sources[index] = ProxyMatches(index, name, parent, source.selectable, source.states)
        if (!query.isEmpty) filter(reset = false)
    }

    internal fun selected(group: Int) = sources.getOrNull(group)?.parent?.now

    internal fun search(text: String) {
        query = ProxyQuery(text)
        projection = emptyArray()
        selections = emptyList()
        if (query.isEmpty) {
            filtering?.cancel()
            filtering = null
            active = -1
            pendingReset = false
            if (visibility == VISIBLE) {
                visibility = GONE
                clearContent()
                visibilityChanged(false)
            }
        } else {
            if (active < 0) active = originalGroup()
            filter(reset = true)
        }
    }

    private fun filter(reset: Boolean) {
        filtering?.cancel()
        pendingReset = pendingReset || reset
        val request = query
        filtering = scope.launch(Dispatchers.Main.immediate) {
            delay(if (reset) 90 else 32)
            val snapshot = sources.copyOf()
            val previous = projection
            val results = withContext(worker) {
                Array(snapshot.size) { i ->
                    val group = snapshot[i] ?: return@Array null
                    val old = previous.getOrNull(i)
                    if (old?.source === group) return@Array old
                    val matches = group.nodes.filterIndexed { index, state ->
                        if (index % 64 == 0) ensureActive()
                        request.matches(state.proxy)
                    }
                    Projection(group, if (matches.isEmpty()) null else group.copy(nodes = matches))
                }
            }
            ensureActive()
            if (query === request && isAttachedToWindow) {
                projection = results
                show(results.mapNotNull { it?.match }, pendingReset)
                pendingReset = false
            }
        }
    }

    private fun clearContent() {
        removeAllViews()
        pages = null
        pager = null
        tabs = null
        groups = null
        grid = null
        shown = emptyList()
    }

    private fun show(rows: List<ProxyMatches>, reset: Boolean) {
        val changed = rows.size != shown.size || rows.indices.any {
            rows[it].index != shown[it].index || rows[it].name != shown[it].name
        }
        // A selector can affect a link in another group, even when filtered out itself.
        // Restrict local range updates to stable selections, geometry and click targets.
        val selected = sources.map { it?.parent?.now }
        val incremental = !reset && !changed && config.proxyLine == columns && selected == selections &&
            rows.indices.all { i ->
                val row = rows[i]
                val old = shown[i]
                row === old || (row.nodes.size == old.nodes.size &&
                    row.parent === old.parent && row.selectable == old.selectable)
            }
        if (changed) clearContent()
        selections = selected
        columns = config.proxyLine
        shown = rows
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            visibilityChanged(true)
        }
        if (rows.isEmpty()) {
            if (childCount == 0) addView(context.widgetText(16).apply {
                setText(R.string.sheet_no_matches)
                gravity = Gravity.CENTER
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            }, MATCH_PARENT, MATCH_PARENT)
        } else if (grouped) {
            if (groups == null) createList()
            groups!!.setMatches(rows, incremental)
            if (reset) grid?.scrollToPositionWithOffset(0, 0)
        } else {
            if (pages == null) createPages()
            pages!!.submit(reset, incremental)
        }
    }

    private fun deliver(position: Int, node: String, action: (Int, String) -> Unit) {
        val row = shown.getOrNull(position) ?: return
        val source = sources[row.index] ?: return
        // A reload may have replaced just this group while a previous projection was displayed.
        if (source.selectable != row.selectable || !query.matchesName(source, node)) return
        action(row.index, node)
    }

    private fun ProxyQuery.matchesName(row: ProxyMatches, node: String) =
        !isEmpty && row.nodes.any { it.proxy.name == node && matches(it.proxy) }

    private fun createList() {
        val manager = GridLayoutManager(context, 6)
        grid = manager
        val adapter = GroupedProxyAdapter(
            config, shown.map { it.name }, -1,
            { i, name -> deliver(i, name, select) }, { i, name -> deliver(i, name, test) },
            testGroup = {}, // A whole-group test could probe hidden nodes.
            locate = { index ->
                groups?.selectedPosition(index)?.let { manager.scrollToPositionWithOffset(it, 0) }
            },
            collapsedChanged = {}, filtered = true,
        )
        groups = adapter
        manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) =
                if (adapter.isHeader(position)) 6 else manager.run { config.spanSize(width - paddingLeft - paddingRight) }
        }
        addView(RecyclerView(context).apply {
            layoutManager = manager
            this.adapter = adapter
            itemAnimator = null
            setPaddingRelative(context.dp(12), 0, context.dp(12), context.dp(8))
        }, MATCH_PARENT, MATCH_PARENT)
    }

    private fun createPages() {
        val current = shown.indexOfFirst { it.index == active }.coerceAtLeast(0)
        active = shown[current].index
        val strip = LayoutInflater.from(context).inflate(R.layout.proxy_search_tabs, this, false) as TabLayout
        tabs = strip
        val colors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(context.resolveThemedColor(R.attr.dashOnAccentColor),
                context.resolveThemedColor(R.attr.dashTextSecondary))
        )
        for (match in shown) {
            val chip = LayoutInflater.from(context).inflate(R.layout.item_dash_tab, strip, false) as TextView
            chip.text = match.name
            chip.setTextColor(colors)
            strip.addTab(strip.newTab().setText(match.name).setCustomView(chip), false)
        }
        addView(strip)
        val content = ProxyGroupHost(context)
        val view = ViewPager2(context)
        val adapter = Pages()
        pages = adapter
        pager = view
        view.adapter = adapter
        content.addView(view, MATCH_PARENT, MATCH_PARENT)
        addView(content, LayoutParams(MATCH_PARENT, 0, 1f))
        content.bind(view, strip, current) { index ->
            if (pager === view) active = shown[index].index
        }
        shown.indices.forEach(content::groupLoaded)
    }

    private inner class Pages : SlidingPageAdapter<ProxyPageFactory.Holder>() {
        private val factory = ProxyPageFactory(config)
        private var queryVersion = 0
        private val adapters = shown.indices.map { index ->
            ProxyAdapter(config, { deliver(index, it, select) }, { deliver(index, it, test) })
        }

        override fun getItemCount() = adapters.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = factory.newInstance().apply {
            recyclerView.setPaddingRelative(context.dp(12), 0, context.dp(12), context.dp(8))
            recyclerView.itemAnimator = null
        }

        override fun bindPage(holder: ProxyPageFactory.Holder, position: Int) {
            val list = holder.recyclerView
            if (list.adapter === adapters[position] && list.tag == queryVersion) return
            list.tag = queryVersion
            list.adapter = adapters[position]
            list.scrollToPosition(0)
        }

        fun submit(reset: Boolean, incremental: Boolean = false) {
            for ((position, row) in shown.withIndex()) {
                val adapter = adapters[position]
                if (incremental) {
                    adapter.updateMatches(row) { start, count -> adapter.notifyItemRangeChanged(start, count) }
                    continue
                }
                adapter.states = row.nodes
                adapter.selectable = row.selectable
                adapter.notifyDataSetChanged()
            }
            if (reset) {
                queryVersion++
                notifyDataSetChanged()
            }
        }

        fun locate(): Boolean {
            val view = pager ?: return false
            val index = view.currentItem
            val row = shown.getOrNull(index) ?: return false
            val target = row.nodes.indexOfFirst { it.proxy.name == row.parent.now }
            if (target < 0) return false
            val holder = (view.getChildAt(0) as RecyclerView).findViewHolderForAdapterPosition(index)
                as? ProxyPageFactory.Holder ?: return false
            (holder.recyclerView.layoutManager as GridLayoutManager).scrollToPositionWithOffset(target, 0)
            return true
        }
    }

    internal fun locate() = pages?.locate() == true

    internal fun refresh() {
        groups?.notifyDataSetChanged()
        pages?.submit(false)
    }

    internal fun consumesSwipe(y: Float, dx: Float): Boolean {
        val view = pager ?: return false
        val strip = tabs ?: return false
        if (y < strip.bottom) return strip.canScrollHorizontally(if (dx > 0) -1 else 1)
        return view.canScrollHorizontally(if (dx > 0) -1 else 1)
    }

    override fun onDetachedFromWindow() {
        if (::scope.isInitialized) search("")
        super.onDetachedFromWindow()
    }
}

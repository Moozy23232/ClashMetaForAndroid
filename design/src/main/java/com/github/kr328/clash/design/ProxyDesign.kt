package com.github.kr328.clash.design

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.adapter.GroupedProxyAdapter
import com.github.kr328.clash.design.component.ProxyGroupHeader
import com.github.kr328.clash.design.view.ProxyGroupPicker
import com.github.kr328.clash.design.view.dp
import com.github.kr328.clash.design.util.bindInsets
import com.github.kr328.clash.design.util.invalidateChildren
import android.widget.Toast
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyMenu
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.databinding.DesignProxyBinding
import com.github.kr328.clash.design.model.DelayTests
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.getPixels
import com.github.kr328.clash.design.util.applyTabTitle
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyDesign(
    context: Context,
    overrideMode: TunnelState.Mode?,
    private val groupNames: List<String>,
    uiStore: UiStore,
    /** Offline preview while the core is stopped: read-only, no tests. */
    private val offline: Boolean = false,
) : Design<ProxyDesign.Request>(context) {
    sealed class Request {
        object ReloadAll : Request()
        object ReLaunch : Request()

        data class PatchMode(val mode: TunnelState.Mode?) : Request()
        data class Select(val index: Int, val name: String) : Request()
        data class UrlTest(val index: Int, val node: String? = null) : Request()
    }

    private val binding = DesignProxyBinding
        .inflate(context.layoutInflater, context.root, false)

    private val extraHeaderHeight = if (offline && groupNames.isNotEmpty()) {
        val notice = binding.offlineView
        notice.visibility = View.VISIBLE
        notice.maxLines = 1
        notice.ellipsize = android.text.TextUtils.TruncateAt.END
        // Use the actual font metrics, including fallback fonts and Android's font scaling.
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        notice.measure(spec, spec)
        val noticeHeight = maxOf(notice.layoutParams.height, notice.measuredHeight)
        notice.layoutParams.height = noticeHeight

        // The offline page lives in the shell. Before Android 14, linear font scaling
        // can also grow its single-line title past the toolbar's minimum height.
        val title = checkNotNull(binding.activityBarLayout.findViewById<TextView>(R.id.activity_bar_title_view))
        title.setText(R.string.proxy)
        title.measure(spec, spec)
        noticeHeight + (title.measuredHeight - context.getPixels(R.dimen.toolbar_height)).coerceAtLeast(0)
    } else 0

    private val config = ProxyViewConfig(context, uiStore.proxyLine, nested = uiStore.proxyGrouped)
    private val grouped = uiStore.proxyGrouped
    private val initialGroup = groupNames.indexOf(uiStore.proxyLastGroup).coerceAtLeast(0)
    private var groupedAdapter: GroupedProxyAdapter? = null
    private var groupPicker: ProxyGroupPicker? = null
    private var stickyHeader: ProxyGroupHeader? = null
    private var pinnedGroup = -1

    private fun activeGroup(): Int {
        val a = groupedAdapter ?: return binding.pagesView.currentItem
        val manager = binding.groupedView.layoutManager as GridLayoutManager
        return a.groupAt(manager.findFirstVisibleItemPosition()).takeIf { it >= 0 } ?: initialGroup
    }


    private val menu: ProxyMenu by lazy {
        ProxyMenu(context, binding.menuView, overrideMode, uiStore, requests) {
            config.proxyLine = uiStore.proxyLine
            groupedAdapter?.updateColumns()
            (binding.pagesView.adapter as? ProxyPageAdapter)?.updateColumns()
            binding.searchResults.refresh()
        }
    }

    private val adapter: ProxyPageAdapter
        get() = binding.pagesView.adapter!! as ProxyPageAdapter

    private var horizontalScrolling = false
    private val verticalBottomScrolled: Boolean
        get() = if (grouped) false else adapter.states[binding.pagesView.currentItem].bottom
    private val tests = DelayTests(::refreshTesting)
    private val urlTesting: Boolean get() = tests.testing(activeGroup())

    override val root: View = binding.root

    suspend fun updateGroup(
        position: Int,
        proxies: List<Proxy>,
        selectable: Boolean,
        parent: ProxyState,
        links: Map<String, ProxyState>
    ) {
        val groupedList = groupedAdapter
        if (groupedList != null) {
            if (!groupedList.updateGroup(position, proxies, selectable, parent, links)) return
            binding.groupedView.post { refreshSticky(true) }
        } else {
            if (!adapter.updateAdapter(position, proxies, selectable, parent, links)) return
            // The first snapshot (even an empty group) is always committed. A superseded
            // worker must not release a pending jump before that first commit.
            binding.groupHost.groupLoaded(position)
        }

        withContext(Dispatchers.Main.immediate) {
            val source = groupedList?.source(position) ?: adapter.source(position)
            updateTesting(position, source)
            binding.searchResults.source(position, groupNames[position], parent, source)
            updateUrlTestButtonStatus()
        }
    }

    suspend fun requestRedrawVisible() {
        withContext(Dispatchers.Main.immediate) {
            redrawNodes()
        }
    }

    private fun redrawNodes() {
        binding.searchResults.refresh()
        val groupedList = groupedAdapter
        if (groupedList == null) {
            if (binding.pagesView.adapter != null) adapter.requestRedrawVisible()
            return
        }
        val list = binding.groupedView
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            val position = list.getChildAdapterPosition(child)
            val group = groupedList.groupAt(position)
            if (child is ProxyGroupHeader && group >= 0)
                groupedList.bindHeader(child, group)
        }
        list.invalidateChildren()
        refreshSticky(true)
    }

    suspend fun showModeSwitchTips() {
        withContext(Dispatchers.Main.immediate) {
            Toast.makeText(context, R.string.mode_switch_tips, Toast.LENGTH_LONG).show()
        }
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)
        binding.activityBarLayout.background = null
        binding.headerGlass.bind(binding.proxyContent, context.resolveThemedColor(R.attr.dashBackground))
        binding.headerGlass.setHeaderFade(14f)

        if (groupNames.isEmpty()) binding.openSearch.visibility = View.GONE
        else setupSearch()
        binding.menuView.setOnClickListener {
            menu.show()
        }

        if (groupNames.isEmpty()) {
            binding.emptyView.visibility = View.VISIBLE

            binding.urlTestView.visibility = View.GONE
            binding.tabLayoutView.visibility = View.GONE
            binding.elevationView.visibility = View.GONE
            binding.pagesView.visibility = View.GONE
            binding.urlTestFloatView.visibility = View.GONE
        } else if (grouped) {
            setupGrouped(groupNames, uiStore)
        } else {
            binding.urlTestFloatView.supportImageTintList = ColorStateList.valueOf(
                context.resolveThemedColor(R.attr.dashOnAccentColor)
            )
            binding.urlTestFloatView.backgroundTintList = ColorStateList.valueOf(
                context.resolveThemedColor(R.attr.dashAccent)
            )
            // Group chips use a custom centered TextView (item_dash_tab)
            // instead of TabLayout's built-in tab text, whose alignment
            // inside the pill background was off-center.
            val chipTextColors = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_selected),
                    intArrayOf()
                ),
                intArrayOf(
                    context.resolveThemedColor(R.attr.dashOnAccentColor),
                    context.resolveThemedColor(R.attr.dashTextSecondary)
                )
            )

            binding.pagesView.apply {
                adapter = ProxyPageAdapter(
                    surface,
                    config,
                    List(groupNames.size) { index ->
                        ProxyAdapter(
                            config,
                            clicked = { name ->
                                if (offline) showRequiresRunning()
                                else requests.trySend(Request.Select(index, name))
                            },
                            delayClicked = { name ->
                                if (offline) showRequiresRunning()
                                else requests.trySend(Request.UrlTest(index, name))
                            }
                        )
                    },
                    extraTopPx = extraHeaderHeight
                ) {
                    if (it == currentItem)
                        updateUrlTestButtonStatus()
                }
                registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageScrollStateChanged(state: Int) {
                        horizontalScrolling = state != ViewPager2.SCROLL_STATE_IDLE

                        updateUrlTestButtonStatus()
                    }
                })
            }

            val tabs = binding.tabLayoutView
            groupNames.forEach { name ->
                val tab = tabs.newTab()
                tab.text = name
                tab.customView = (context.layoutInflater.inflate(
                    R.layout.item_dash_tab, tabs, false
                ) as TextView).apply {
                    text = name
                    setTextColor(chipTextColors)
                }
                tabs.addTab(tab, false)
            }
            if (groupNames.size > 1) {
                // Keep a centered long name clear of both edge fades, including in split screen.
                tabs.addOnLayoutChangeListener { view, l, _, r, _, oldL, _, oldR, _ ->
                    if (r - l != oldR - oldL) {
                        val limit = (view.width - view.paddingLeft - view.paddingRight -
                            2 * view.horizontalFadingEdgeLength).coerceAtLeast(context.dp(48))
                        for (index in 0 until tabs.tabCount) {
                            (tabs.getTabAt(index)?.customView as? TextView)?.maxWidth = limit
                        }
                    }
                }
                binding.urlTestLayout.visibility = View.GONE
                binding.groupPickerSlot.visibility = View.VISIBLE
                groupPicker = ProxyGroupPicker(binding.groupPicker, tabs, groupNames)
                // Indicate an in-flight group test without hiding or blocking the picker.
                val size = context.dp(18)
                binding.urlTestLayout.removeView(binding.urlTestProgressView)
                binding.groupPickerSlot.addView(binding.urlTestProgressView, FrameLayout.LayoutParams(
                    size, size, android.view.Gravity.TOP or android.view.Gravity.END
                ))
            }
            binding.groupHost.bind(binding.pagesView, tabs, initialGroup) { position ->
                groupPicker?.selectionChanged(position)
                uiStore.proxyLastGroup = groupNames[position]
                updateUrlTestButtonStatus()
            }
        }
    }

    private fun setupSearch() {
        binding.searchBar.attach(root, this, config, groupNames.size, grouped, offline, ::activeGroup,
            locateOriginal = { index, name -> adapter.locate(index, name) },
            select = { index, name -> requests.trySend(Request.Select(index, name)) },
            test = { index, name -> requests.trySend(Request.UrlTest(index, name)) },
            restoreSticky = { refreshSticky(true) },
            updateButtons = ::updateUrlTestButtonStatus,
        )
    }

    fun closeSearch() = groupPicker?.dismiss() == true || binding.searchBar.dismiss()

    private fun setupGrouped(groupNames: List<String>, uiStore: UiStore) {
        binding.pagesView.visibility = View.GONE
        binding.tabLayoutView.visibility = View.GONE
        binding.urlTestFloatView.visibility = View.GONE
        val list = binding.groupedView
        val manager = GridLayoutManager(context, 6)
        val a = GroupedProxyAdapter(
            config, groupNames, initialGroup,
            { group, name ->
                if (offline) showRequiresRunning() else requests.trySend(Request.Select(group, name))
            },
            { group, name ->
                if (offline) showRequiresRunning() else requests.trySend(Request.UrlTest(group, name))
            },
            { group -> requestGroupTesting(group) },
            { group ->
                groupedAdapter?.selectedPosition(group)?.let { position ->
                    val offset = stickyHeader?.height ?: 0
                    manager.scrollToPositionWithOffset(position, offset)
                }
            },
            { list.post { refreshSticky(true) } }
        )
        groupedAdapter = a
        manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (a.isHeader(position)) 6 else manager.run { config.spanSize(width - paddingLeft - paddingRight) }
        }
        list.layoutManager = manager
        list.adapter = a
        list.itemAnimator = null
        list.bindInsets(surface,
            context.getPixels(R.dimen.toolbar_height) + extraHeaderHeight,
            context.getPixels(R.dimen.dash_fab_clearance),
            context.getPixels(R.dimen.dash_page_padding))
        list.visibility = View.VISIBLE
        stickyHeader = ProxyGroupHeader(context, pinned = true).also { header ->
            binding.stickyGroup.addView(header, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val pad = context.getPixels(R.dimen.dash_page_padding)
                marginStart = pad
                marginEnd = pad
            })
        }
        binding.stickyGroup.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            refreshSticky()
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                refreshSticky()
            }
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    uiStore.proxyLastGroup = groupNames[activeGroup()]
                    updateUrlTestButtonStatus()
                }
            }
        })
        list.post {
            manager.scrollToPositionWithOffset(a.headerPosition(initialGroup), 0)
        }
    }

    private fun refreshSticky(force: Boolean = false) {
        if (binding.searchResults.visibility == View.VISIBLE) return
        val a = groupedAdapter ?: return
        val header = stickyHeader ?: return
        val list = binding.groupedView
        val manager = list.layoutManager as GridLayoutManager
        val group = a.groupAt(manager.findFirstVisibleItemPosition())
        if (group < 0) {
            binding.stickyGroup.visibility = View.GONE
            return
        }
        val firstHeader = manager.findViewByPosition(a.headerPosition(group))
        val top = list.paddingTop
        if (firstHeader != null && firstHeader.top >= top) {
            binding.stickyGroup.visibility = View.GONE
            pinnedGroup = -1
            return
        }
        if (force || pinnedGroup != group) {
            a.bindHeader(header, group)
            pinnedGroup = group
        }
        val next = manager.findViewByPosition(a.headerPosition(group + 1))
        val push = if (next == null) 0 else minOf(0, next.top - top - header.height)
        binding.stickyGroup.translationY = (top + push).toFloat()
        binding.stickyGroup.visibility = View.VISIBLE
    }

    /** Embedded as a shell tab page: fixed title, no back arrow. */
    fun setTabTitle() {
        binding.activityBarLayout.applyTabTitle(context, R.string.proxy)
        binding.activityBarLayout.background = null
    }

    /**
     * Whether the inner horizontal scrollers (group chips / group pager)
     * can still consume a swipe starting at (x, y) in this page's
     * coordinates. Used by the shell to decide tab-swipe vs group-swipe.
     */
    fun canConsumeHorizontalSwipe(x: Float, y: Float, dx: Float): Boolean {
        if (binding.searchResults.visibility == View.VISIBLE)
            return binding.searchResults.consumesSwipe(y, dx)
        if (binding.pagesView.visibility != View.VISIBLE) return false

        val tab = binding.tabLayoutView
        val strip = binding.groupStrip
        val tabTop = binding.headerFrame.top + binding.headerLayout.top + strip.top + tab.top
        if (strip.isShown && y >= tabTop && y <= tabTop + tab.height) {
            val localX = x - binding.headerFrame.left - binding.headerLayout.left - strip.left
            return localX >= tab.left && localX < tab.right &&
                tab.canScrollHorizontally(if (dx > 0) -1 else 1)
        }

        val count = binding.pagesView.adapter?.itemCount ?: 0
        val rtl = binding.pagesView.layoutDirection == View.LAYOUT_DIRECTION_RTL
        return if ((dx > 0) != rtl) {
            binding.pagesView.currentItem > 0
        } else {
            binding.pagesView.currentItem < count - 1
        }
    }

    suspend fun runDelayTest(index: Int, node: String?, check: suspend () -> Unit) {
        if (offline || index !in groupNames.indices) return
        tests.run(index, node, check)
    }

    fun cancelTests() = tests.cancel()

    private fun updateTesting(index: Int, source: ProxyAdapter) {
        groupedAdapter?.setTesting(index, tests.testing(index))
        source.states.forEach { it.testing = tests.testing(index, it.proxy.name) }
    }

    private fun refreshTesting(index: Int) {
        updateTesting(index, groupedAdapter?.source(index) ?: adapter.source(index))
        redrawNodes()
        updateUrlTestButtonStatus()
    }

    private fun showRequiresRunning() {
        Toast.makeText(context, R.string.dash_requires_running, Toast.LENGTH_SHORT)
            .show()
    }

    fun requestUrlTesting() {
        if (offline) {
            showRequiresRunning()
            return
        }

        requestGroupTesting(activeGroup())
    }

    private fun requestGroupTesting(index: Int) {
        if (offline) {
            showRequiresRunning()
            return
        }
        if (!tests.testing(index)) requests.trySend(Request.UrlTest(index))
    }

    private fun updateUrlTestButtonStatus() {
        if (grouped || binding.searchBar.visibility == View.VISIBLE) {
            binding.urlTestFloatView.visibility = View.GONE
        } else if (horizontalScrolling || urlTesting || (groupPicker == null && verticalBottomScrolled)) {
            // With the picker, the FAB is the only group test action. The list already
            // reserves dash_fab_clearance below the last row.
            binding.urlTestFloatView.hide()
        } else {
            binding.urlTestFloatView.show()
        }

        binding.urlTestView.visibility =
            if (groupPicker == null && !urlTesting) View.VISIBLE else View.GONE
        binding.urlTestProgressView.visibility = if (urlTesting) View.VISIBLE else View.GONE
    }
}

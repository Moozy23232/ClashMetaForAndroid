package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.SlidingPageAdapter
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyPageFactory
import com.github.kr328.clash.design.ui.Surface
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w360dp-h780dp-mdpi")
class ProxyGroupHostTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        controller.pause().stop().destroy()
    }

    private val colors = IntArray(9) { 0xff203040.toInt() + it * 0x101504 }
    private val selected = mutableListOf<Int>()
    private var nodeClicks = 0
    private lateinit var host: ProxyGroupHost
    private lateinit var pager: ViewPager2
    private lateinit var tabs: TabLayout

    private fun frames(count: Int) {
        repeat(count) { shadowOf(Looper.getMainLooper()).idleFor(16L, TimeUnit.MILLISECONDS) }
    }

    private fun setup(rtl: Boolean = false, initial: Int = 0, delayed: Int = -1, grid: Boolean = false) {
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val info = activity.applicationInfo
        info.flags = info.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val context = ContextThemeWrapper(activity, if (rtl) R.style.AppThemeLight else R.style.AppThemeDark)
        host = ProxyGroupHost(context)
        tabs = TabLayout(context)
        tabs.tabMode = TabLayout.MODE_SCROLLABLE
        pager = ViewPager2(context)
        pager.adapter = object : SlidingPageAdapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = colors.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val page = if (grid) RecyclerView(context).apply {
                    layoutManager = GridLayoutManager(context, 2)
                    itemAnimator = null
                } else View(parent.context).apply {
                    layoutParams = ViewGroup.LayoutParams(-1, -1)
                    setOnClickListener { nodeClicks++ }
                }
                page.layoutParams = ViewGroup.LayoutParams(-1, -1)
                return object : RecyclerView.ViewHolder(page) {}
            }
            override fun bindPage(holder: RecyclerView.ViewHolder, position: Int) {
                val page = holder.itemView
                if (page !is RecyclerView) {
                    page.setBackgroundColor(colors[position])
                    return
                }
                if (page.tag == position) return
                page.tag = position
                val config = ProxyViewConfig(context, 2)
                page.setBackgroundColor(if (rtl) 0xfff7f3f1.toInt() else 0xff161212.toInt())
                val shared = (1..24).map { "Region $it" }
                val names = if (position == 0) listOf("Auto", "Fallback") + shared else shared
                val state = ProxyState("Region ${position + 1}")
                page.adapter = ProxyAdapter(config, { nodeClicks++ }).apply {
                    selectable = true
                    states = names.mapIndexed { index, name ->
                        val proxy = Proxy(name, name, "Example", "Example", 30 + index, false)
                        ProxyViewState(config, proxy, state, null)
                    }
                }
            }
        }
        for (i in colors.indices) {
            val tab = tabs.newTab()
            tab.text = "Group $i"
            tab.customView = TextView(context).apply { text = tab.text }
            tabs.addTab(tab, false)
        }
        host.addView(pager)
        host.bind(pager, tabs, initial) { selected.add(it) }
        for (i in colors.indices) if (i != delayed) host.groupLoaded(i)
        val parent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            addView(tabs, LinearLayout.LayoutParams(300, 52))
            addView(host, LinearLayout.LayoutParams(300, if (grid) 510 else 160))
        }
        activity.setContentView(parent)
        frames(8)
        assertEquals(300, host.width)
        assertEquals(initial, pager.currentItem)
        assertEquals(initial, tabs.selectedTabPosition)
        assertEquals(rtl, host.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        selected.clear()
    }

    private fun tap(i: Int) {
        val strip = tabs.getChildAt(0) as ViewGroup
        strip.getChildAt(i).performClick()
    }

    private val bitmap by lazy { Bitmap.createBitmap(300, 160, Bitmap.Config.ARGB_8888) }
    private fun scan(from: Int, to: Int): Int {
        bitmap.eraseColor(0)
        host.draw(Canvas(bitmap))
        var destination = 0
        for (x in 0 until bitmap.width) {
            val color = bitmap.getPixel(x, 80)
            if (color == colors[to]) destination++
            else assertEquals("unexpected page or blank at x=$x", colors[from], color)
        }
        return destination
    }

    @Test fun farSelectionsContainOnlySourceAndDestination() {
        for (rtl in listOf(false, true)) {
            setup(rtl)
            for (to in listOf(1, 0, 2, 5, 0, 8, 1)) {
                val from = pager.currentItem
                selected.clear()
                tap(to)
                val counts = List(24) {
                    frames(1)
                    scan(from, to)
                }
                assertEquals(listOf(to), selected)
                assertTrue("no slide $counts", counts.count { it in 1..299 } >= 6)
                assertTrue("non-monotonic $counts", counts.zipWithNext().all { it.first <= it.second })
                assertEquals(300, counts.last())
                assertEquals(to, tabs.selectedTabPosition)
                assertEquals(to, pager.currentItem)
            }
        }
    }

    @Test fun restoreDelayedContentRetargetAndReload() {
        setup(initial = 6, delayed = 1)
        tap(1)
        repeat(8) { frames(1); assertEquals(0, scan(6, 1)) }
        assertEquals(6, tabs.selectedTabPosition)
        host.groupLoaded(1)
        repeat(4) { frames(1); scan(6, 1) }
        tap(4)
        tap(8)
        repeat(28) { frames(1); scan(1, 8) }
        assertEquals(300, scan(6, 8))
        assertEquals(listOf(1, 4, 8), selected)
        tap(8)
        pager.adapter!!.notifyItemChanged(5)
        host.groupLoaded(5)
        frames(5)
        assertEquals(8, pager.currentItem)
        assertEquals(8, tabs.selectedTabPosition)
        assertEquals(listOf(1, 4, 8), selected)
        assertEquals(0, nodeClicks)
    }

    @Test fun slowLoadAndDetachCannotLeaveACover() {
        setup(delayed = 7)
        tap(7)
        frames(72)
        host.groupLoaded(7)
        frames(2)
        assertEquals(0, scan(0, 7))
        assertEquals(0, tabs.selectedTabPosition)
        tap(4)
        repeat(4) { frames(1); scan(0, 4) }
        (host.parent as ViewGroup).removeView(host)
        assertEquals(300, scan(7, 4))
        assertEquals(0, nodeClicks)
    }

    private var touchDownTime = 0L
    private fun touch(action: Int, x: Float) {
        val t = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = t
        val event = MotionEvent.obtain(touchDownTime, t, action, x, 80f, 0)
        host.dispatchTouchEvent(event)
        event.recycle()
        frames(1)
    }

    @Test fun adjacentPagingAndTouchInterruption() {
        setup()
        tap(1)
        assertEquals(ViewPager2.SCROLL_STATE_IDLE, pager.scrollState)
        frames(60)
        assertEquals(300, scan(0, 1))
        tap(6)
        repeat(5) { frames(1); scan(1, 6) }
        touch(MotionEvent.ACTION_DOWN, 190f)
        touch(MotionEvent.ACTION_UP, 190f)
        frames(4)
        assertEquals(0, nodeClicks)
        assertEquals(300, scan(1, 6))
        touch(MotionEvent.ACTION_DOWN, 190f)
        touch(MotionEvent.ACTION_UP, 190f)
        frames(3)
        assertEquals(1, nodeClicks)
        tap(2)
        repeat(4) { frames(1); scan(6, 2) }
        touch(MotionEvent.ACTION_DOWN, 285f)
        for (x in 260 downTo 10 step 25) touch(MotionEvent.ACTION_MOVE, x.toFloat())
        touch(MotionEvent.ACTION_UP, 5f)
        frames(60)
        assertEquals(3, pager.currentItem)
        assertEquals(3, tabs.selectedTabPosition)
        assertEquals(300, scan(2, 3))
        assertEquals(1, nodeClicks)
    }

    @Test fun aPendingTabCannotOverrideANewerTapOrTouch() {
        setup(delayed = 4)
        tap(4)
        tap(1)
        host.groupLoaded(4)
        frames(4)
        assertEquals(1, pager.currentItem)
        setup(delayed = 4)
        tap(4)
        touch(MotionEvent.ACTION_DOWN, 80f)
        touch(MotionEvent.ACTION_UP, 80f)
        host.groupLoaded(4)
        frames(4)
        assertEquals(0, pager.currentItem)
        assertEquals(0, tabs.selectedTabPosition)
    }

    @Test fun overlappingGridsOnlyShowTranslatedSourceAndDestination() {
        for (rtl in listOf(false, true)) {
            setup(rtl = rtl, grid = true)
            val list = pager.getChildAt(0) as RecyclerView
            fun capture() = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888).also {
                host.draw(Canvas(it))
            }
            val initial = capture()
            for (to in listOf(7, 0, 1, 0, 2, 5, 8, 0)) {
                val old = capture()
                val direction = to.compareTo(pager.currentItem) * if (rtl) -1 else 1
                tap(to)
                val observed = List(24) {
                    frames(1)
                    val offset = list.findViewHolderForAdapterPosition(to)?.itemView?.translationX?.toInt()
                        ?: direction * host.width
                    offset to capture()
                }
                val new = observed.last().second
                assertFalse(old.sameAs(new))
                assertTrue(observed.any { it.first * direction in 1 until host.width })
                if (to == 0) assertTrue(initial.sameAs(new))
                val expected = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                val a = IntArray(host.width * host.height)
                val b = IntArray(a.size)
                observed.forEachIndexed { i, (x, frame) ->
                    expected.eraseColor(0)
                    val canvas = Canvas(expected)
                    canvas.drawBitmap(old, (x - direction * host.width).toFloat(), 0f, null)
                    canvas.drawBitmap(new, x.toFloat(), 0f, null)
                    // Native Skia re-rasterizes clipped antialiased edges. Allow less than
                    // 0.4% differing pixels, while scan() checks every tagged column exactly.
                    expected.getPixels(a, 0, host.width, 0, 0, host.width, host.height)
                    frame.getPixels(b, 0, host.width, 0, 0, host.width, host.height)
                    val changed = a.indices.count { a[it] != b[it] }
                    assertTrue("wrong grid at $i offset $x to $to rtl=$rtl diff=$changed", changed < a.size / 250)
                }
                assertEquals(to, pager.currentItem)
                assertEquals(to, tabs.selectedTabPosition)
                old.recycle()
                expected.recycle()
                observed.forEach { it.second.recycle() }
            }
            tap(2)
            tap(7)
            tap(1)
            tap(0)
            repeat(12) {
                frames(1)
                val frame = capture()
                assertTrue("rapid retarget exposed another grid", initial.sameAs(frame))
                frame.recycle()
            }
            assertEquals(0, nodeClicks)
            initial.recycle()
        }
    }

    @Test fun realProxyAdapterKeepsEachGroupsScrollPosition() {
        setup(grid = true)
        val config = ProxyViewConfig(host.context, 2)
        val groups = List(9) { group ->
            val state = ProxyState("Node 12")
            ProxyAdapter(config, { nodeClicks++ }, { nodeClicks++ }).apply {
                selectable = true
                states = List(120) { index ->
                    val name = "Node $index"
                    val node = Proxy(name, name, "Group $group", "Example", 20 + index, false)
                    ProxyViewState(config, node, state, null)
                }
            }
        }
        pager.adapter = ProxyPageAdapter(Surface(), config, groups) {}
        val list = pager.getChildAt(0) as RecyclerView
        fun viewport(position: Int): Pair<Int, Int> {
            val page = list.findViewHolderForAdapterPosition(position) as ProxyPageFactory.Holder
            assertSame(groups[position], page.recyclerView.adapter)
            val grid = page.recyclerView.layoutManager as GridLayoutManager
            val index = grid.findFirstVisibleItemPosition()
            return index to grid.findViewByPosition(index)!!.top
        }
        fun scroll(position: Int, y: Int): Pair<Int, Int> {
            val page = list.findViewHolderForAdapterPosition(position) as ProxyPageFactory.Holder
            page.recyclerView.scrollBy(0, y)
            frames(4)
            return viewport(position)
        }
        frames(8)
        val origin = scroll(0, 432)
        tap(7)
        frames(24)
        val far = scroll(7, 996)
        assertNotEquals(origin, far)
        for (target in listOf(0, 7, 1, 3, 5, 0, 7)) {
            tap(target)
            frames(8)
            groups[target].notifyItemRangeChanged(0, groups[target].itemCount)
            frames(17)
            if (target == 0) assertEquals(origin, viewport(target))
            if (target == 7) assertEquals(far, viewport(target))
        }
        assertEquals(0, nodeClicks)
    }

    @Test fun fastRetargetAndDisabledMotion() {
        setup()
        tap(7)
        repeat(6) { frames(1); scan(0, 7) }
        tap(2)
        val counts = List(24) { frames(1); scan(7, 2) }
        assertTrue(counts.any { it in 1..299 })
        assertEquals(300, counts.last())
        assertEquals(listOf(7, 2), selected)
        val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        android.provider.Settings.Global.putFloat(activity.contentResolver, key, 0f)
        try {
            tap(8)
            frames(1)
            assertEquals(300, scan(2, 8))
        } finally {
            android.provider.Settings.Global.putFloat(activity.contentResolver, key, 1f)
        }
    }
}

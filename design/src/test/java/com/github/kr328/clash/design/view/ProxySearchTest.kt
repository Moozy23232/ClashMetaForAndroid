package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.GroupedProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.component.ProxyGroupHeader
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyQuery
import com.github.kr328.clash.design.model.ProxyState
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class ProxySearchTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val scope = MainScope()
    private val clicks = mutableListOf<Pair<Int, String>>()
    private val tests = mutableListOf<Pair<Int, String>>()
    private lateinit var screen: View
    private lateinit var config: ProxyViewConfig
    private lateinit var bar: ProxySearchBar
    private lateinit var results: ProxySearchResults
    private val input get() = bar.getChildAt(1) as EditText
    private var originalLocated = false

    @After fun tearDown() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private fun view(id: Int) = checkNotNull(screen.findViewById<View>(id))
    private fun children(v: View): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { children(v.getChildAt(it)) }
        else listOf(v)

    private fun flush(ms: Long = 170) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        val w = screen.layoutParams.width
        screen.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(790, View.MeasureSpec.EXACTLY))
        screen.layout(0, 0, w, 790)
    }

    private fun source(index: Int, name: String, region: String, count: Int = 6) {
        val parent = ProxyState("$region 02")
        val adapter = ProxyAdapter(config, {}).apply {
            selectable = true
            states = List(count) {
                val title = "$region " + (it + 1).toString().padStart(2, '0')
                val proxy = Proxy(title, title, "VLESS · TLS", "VLESS", it * 38 + 49, false)
                ProxyViewState(config, proxy, parent, null)
            }
        }
        results.source(index, name, parent, adapter)
    }

    private fun open(grouped: Boolean, w: Int = 390, scale: Float = 1f, rtl: Boolean = false,
                     offline: Boolean = false, dark: Boolean = grouped) {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        val ctx = ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        screen = LayoutInflater.from(ctx).inflate(R.layout.design_proxy, null)
        screen.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        view(R.id.url_test_float_view).visibility = View.GONE
        view(R.id.grouped_view).visibility = if (grouped) View.VISIBLE else View.GONE
        view(R.id.group_host).visibility = if (grouped) View.GONE else View.VISIBLE
        view(R.id.tab_layout_view).visibility = if (grouped) View.GONE else View.VISIBLE
        if (offline) view(R.id.offline_view).visibility = View.VISIBLE
        results = view(R.id.search_results) as ProxySearchResults
        bar = view(R.id.search_bar) as ProxySearchBar
        config = ProxyViewConfig(ctx, 2, nested = grouped)
        bar.attach(screen, scope, config, 5, grouped, offline, { 4 },
            { i, name -> originalLocated = i == 4 && name == "US West 02"; originalLocated },
            { i, name -> clicks.add(i to name) }, { i, name -> tests.add(i to name) },
            {}, {}, Dispatchers.Unconfined)
        activity.setContentView(FrameLayout(activity).apply { addView(screen, w, 790) })
        source(0, "Direct", "Tokyo")
        source(1, "Streaming", "US East")
        source(2, "Automatic", "Frankfurt")
        source(3, "Games", "首尔")
        source(4, "Fallback", "US West")
        flush()
        assertTrue(view(R.id.open_search).performClick())
        flush()
        assertTrue(bar.isShown)
        assertFalse(view(R.id.proxy_toolbar).isShown)
    }

    @Test fun queryAndTabIdentitySurviveTypingReloadAndClose() {
        open(false)
        bar.getChildAt(3).performClick()
        assertTrue(originalLocated)
        input.setText(" 首尔 ")
        input.setText("  uS　tls  vLeSs ")
        flush()
        val tabs = results.getChildAt(0) as TabLayout
        assertEquals(2, tabs.tabCount)
        assertEquals(1, tabs.selectedTabPosition)
        assertTrue(results.locate())
        tabs.getTabAt(0)!!.select()
        flush()
        assertEquals(0, children(results).filterIsInstance<ViewPager2>().single().currentItem)
        val node = children(results).filterIsInstance<ProxyView>().first { it.state!!.title == "US East 01" }
        node.performClick()
        node.onDelayClick!!.invoke()
        assertEquals(listOf(1 to "US East 01"), clicks)
        assertEquals(clicks, tests)
        source(1, "Streaming", "Paris")
        node.performClick()
        node.onDelayClick!!.invoke()
        flush()
        assertEquals(1, clicks.size)
        assertEquals(1, tests.size)
        assertEquals("Fallback", (results.getChildAt(0) as TabLayout).getTabAt(0)!!.text)
        input.setText("首尔")
        flush()
        assertEquals("Games", (results.getChildAt(0) as TabLayout).getTabAt(0)!!.text)
        input.setText("no matching column")
        flush()
        assertTrue(results.getChildAt(0) is TextView)
        assertFalse(results.locate())
        bar.getChildAt(2).performClick()
        assertFalse(results.isShown)
        assertTrue(view(R.id.group_host).isShown)
        input.setText("US")
        assertTrue(bar.dismiss())
        flush()
        assertFalse(results.isShown)
        assertFalse(bar.dismiss())
        assertTrue(view(R.id.proxy_toolbar).isShown)
        assertTrue(ProxyQuery(" 　 ").isEmpty)
    }

    @Test fun groupedResultsCanCollapseLocateAndSelectButOfflineNeverDelivers() {
        for (offline in listOf(true, false)) {
            open(true, offline = offline)
            input.setText("US")
            flush()
            val list = results.getChildAt(0) as RecyclerView
            val adapter = list.adapter as GroupedProxyAdapter
            assertEquals(14, adapter.itemCount)
            val header = list.getChildAt(0) as ProxyGroupHeader
            header.getChildAt(0).performClick()
            flush(420)
            assertEquals(8, adapter.itemCount)
            assertEquals(2, adapter.selectedPosition(0))
            flush()
            assertEquals(14, adapter.itemCount)
            val node = children(results).filterIsInstance<ProxyView>().first { it.state!!.title == "US West 02" }
            assertTrue(node.state!!.selected)
            node.performClick()
            node.onDelayClick!!.invoke()
            assertEquals(if (offline) emptyList() else listOf(4 to "US West 02"), clicks)
            assertEquals(clicks, tests)
            bar.getChildAt(0).performClick()
            flush()
            assertTrue(view(R.id.grouped_view).isShown)
            assertFalse(results.isShown)
        }
    }

    @Test fun refreshReusesOnlyUnchangedInputsWithinThisSearch() {
        for (grouped in listOf(true, false)) {
            open(grouped)
            val parent = ProxyState("Route 2")
            val adapter = ProxyAdapter(config, {}).apply { selectable = true }
            fun state(index: Int, delay: Int = 49): ProxyViewState {
                val title = "Route $index"
                return ProxyViewState(config, Proxy(title, title, "VLESS", "VLESS", delay, false), parent, null)
            }
            var reads = 0
            val observed = List(174) { state(it) }
            adapter.states = object : AbstractList<ProxyViewState>() {
                override val size = observed.size
                override fun get(index: Int): ProxyViewState {
                    reads++
                    return observed[index]
                }
            }
            fun supply() = results.source(4, "Fallback", parent, adapter)
            supply()
            input.setText("Route")
            flush()
            val list = children(results).filterIsInstance<RecyclerView>().first {
                it.adapter is ProxyAdapter || it.adapter is GroupedProxyAdapter
            }
            val changes = mutableListOf<Pair<Int, Int>>()
            list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onChanged() { changes += -1 to -1 }
                override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                    changes += positionStart to itemCount
                }
            })
            assertEquals(174, reads)
            reads = 0
            // A non-matching group changes, but neither selection nor membership does.
            source(0, "Direct", "Tokyo", 10)
            flush()
            assertEquals(0, reads)
            assertTrue(changes.isEmpty())
            adapter.states = observed.toMutableList().apply { this[3] = state(3, 613) }
            supply()
            flush()
            assertEquals(listOf((if (grouped) 4 else 3) to 1), changes)
            fun node(index: Int) = children(results).filterIsInstance<ProxyView>()
                .first { it.state!!.title == "Route $index" }
            assertEquals("613 ms", node(3).state!!.delayText)
            assertTrue(node(2).state!!.selected)
            parent.now = "Route 3"
            supply()
            flush()
            assertTrue(node(3).state!!.selected)
            assertFalse(node(2).state!!.selected)
            // Eligibility can change even when a control still displays the old projection.
            val previous = node(3)
            adapter.selectable = false
            supply()
            val calls = clicks.size
            previous.performClick()
            flush()
            assertEquals(calls, clicks.size)
            assertFalse(node(3).isClickable)
            assertTrue(bar.dismiss())
            flush()
        }
    }

    @Test fun noMatchDoesNotStickWhenAQueryOrSourceChangesDuringDebounce() {
        open(true)
        input.setText("Rome")
        flush()
        assertTrue(results.getChildAt(0) is TextView)
        source(0, "Direct", "Rome")
        source(1, "Streaming", "Rome")
        flush()
        fun count() = (results.getChildAt(0) as RecyclerView).adapter!!.itemCount
        assertEquals(14, count())
        input.setText("Rome 02")
        source(1, "Streaming", "Seoul")
        flush()
        assertEquals(2, count())
        val node = children(results).filterIsInstance<ProxyView>().single()
        assertEquals("Rome 02", node.state!!.title)
        node.performClick()
        assertEquals(listOf(0 to "Rome 02"), clicks)
        source(0, "Direct", "Tokyo")
        input.setText("Seoul")
        source(4, "Fallback", "Seoul")
        flush()
        assertEquals(14, count())
        source(4, "Fallback", "Oslo")
        assertTrue(bar.dismiss())
        flush()
        assertFalse(results.isShown)
        assertTrue(view(R.id.open_search).performClick())
        flush()
        input.setText("Seoul")
        flush()
        assertEquals(7, count())
    }

    private fun checkStrip(strip: TabLayout) {
        val chips = (0 until strip.tabCount).map { strip.getTabAt(it)!!.customView as TextView }
        assertTrue(chips.size >= 2)
        for (chip in chips) {
            val hit = chip.parent as View
            assertEquals(40, chip.height)
            assertTrue(hit.height >= 48)
            assertEquals(4, chip.left)
            assertEquals(4, hit.width - chip.right)
            assertTrue(chip.width in 1 until strip.width)
            assertEquals(1, chip.lineCount)
            assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f,
                chip.resources.displayMetrics), chip.textSize, 1f)
        }
        val bounds = chips.map { chip ->
            val hit = chip.parent as View
            hit.left + chip.left to hit.left + chip.right
        }.sortedBy { it.first }
        bounds.zipWithNext { a, b -> assertEquals(8, b.first - a.second) }
    }

    @Test fun bothStripsKeepIntrinsicPillsAndFullSizeHits() {
        for (rtl in listOf(false, true)) for (dark in listOf(false, true)) {
            open(false, 320, 2f, rtl, offline = true, dark = dark)
            input.setText("US")
            flush()
            checkStrip(results.getChildAt(0) as TabLayout)
            bar.dismiss()
            val strip = view(R.id.tab_layout_view) as TabLayout
            for (title in listOf("Alpha Network", "自动选择", "Long group name ".repeat(9))) {
                val chip = LayoutInflater.from(strip.context).inflate(R.layout.item_dash_tab, strip, false) as TextView
                chip.text = title
                strip.addTab(strip.newTab().setText(title).setCustomView(chip), false)
            }
            flush()
            checkStrip(strip)
            assertTrue(strip.canScrollHorizontally(-1) || strip.canScrollHorizontally(1))
            (strip.getTabAt(2)!!.customView!!.parent as View).performClick()
            flush()
            assertEquals(2, strip.selectedTabPosition)
            assertTrue(view(R.id.offline_view).isShown)
            assertEquals(view(R.id.header_frame).height, view(R.id.header_glass).height)
        }
    }

    @Test fun nestedRowsShareOneSurfaceAndKeepSelectionSeparateFromLatency() {
        for (rtl in listOf(false, true)) for (dark in listOf(false, true)) {
            open(true, rtl = rtl, dark = dark)
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, input.textAlignment)
            source(1, "Streaming", "US East", 5)
            input.setText("US")
            flush()
            val list = results.getChildAt(0) as RecyclerView
            val adapter = list.adapter as GroupedProxyAdapter
            assertEquals(1, list.itemDecorationCount)
            if (dark && android.os.Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { dir ->
                val outDir = java.io.File(dir).apply { mkdirs() }
                val bmp = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val tv = TypedValue()
                screen.context.theme.resolveAttribute(R.attr.dashBackground, tv, true)
                canvas.drawColor(tv.data)
                screen.draw(canvas)
                val name = if (rtl) "proxy_search_dark_rtl.png" else "proxy_search_dark_ltr.png"
                java.io.File(outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            val image = Bitmap.createBitmap(list.width, list.height, Bitmap.Config.ARGB_8888)
            list.draw(Canvas(image))
            val first = list.findViewHolderForAdapterPosition(1)!!.itemView as ProxyView
            val selected = list.findViewHolderForAdapterPosition(2)!!.itemView as ProxyView
            val nextHeader = list.findViewHolderForAdapterPosition(6)!!.itemView
            val x = first.left + first.width / 2
            assertTrue(config.groupSurface != config.unselectedBackground)
            assertEquals(config.groupSurface, image.getPixel(x, first.top))
            assertEquals(config.unselectedBackground, image.getPixel(x, first.top + 6))
            assertEquals(config.groupSurface, image.getPixel(x, first.bottom))
            assertEquals(config.groupSurface, image.getPixel(x, nextHeader.top - 8))
            assertTrue(config.groupSurface != image.getPixel(x, nextHeader.top))
            val info = selected.createAccessibilityNodeInfo()
            assertTrue(info.isSelected)
            assertTrue(info.actionList.any { it.id == R.id.url_test_view })
            val before = tests.size
            val hit = (if (rtl) 25 else first.width - 25).toFloat()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0L, 0L, action, hit, first.height - 26f, 0)
                assertTrue(first.dispatchTouchEvent(event))
                event.recycle()
            }
            assertEquals(before + 1, tests.size)
            assertEquals(1 to "US East 01", tests.last())
            assertTrue(clicks.isEmpty())
            assertTrue(selected.performAccessibilityAction(R.id.url_test_view, null))
            assertEquals(1 to "US East 02", tests.last())
            assertEquals(before + 2, tests.size)
            adapter.toggle(0)
            flush(420)
            image.eraseColor(0)
            list.draw(Canvas(image))
            val folded = list.findViewHolderForAdapterPosition(0)!!.itemView
            assertEquals(1, adapter.headerPosition(1))
            assertTrue(config.groupSurface != image.getPixel(x, folded.bottom - 1))
            assertTrue(config.groupSurface != image.getPixel(list.paddingLeft + 6, folded.bottom - 7))
            assertEquals(config.groupSurface, image.getPixel(x, folded.bottom - 7))
            image.recycle()
            bar.dismiss()
        }
    }

    @Test fun responsiveSearchKeepsControlsAndRealNodesVisible() {
        for (grouped in listOf(false, true)) for ((w, scale) in listOf(
            320 to 2f, 390 to 1f, 720 to 1.4f
        )) for (rtl in listOf(false, true)) {
            open(grouped, w, scale, rtl)
            input.setText("US")
            flush()
            val header = view(R.id.header_frame)
            assertEquals(header.height, view(R.id.header_glass).height)
            assertTrue(header.height in 48..180)
            assertTrue(input.width >= 120 && input.height >= 48)
            assertEquals(header.height - view(R.id.header_layout).paddingBottom, results.paddingTop)
            assertTrue(children(results).any { it is ProxyView && it.width > 0 && it.height > 0 })
            assertEquals(if (w == 320) 6 else 3, config.spanSize(w - 24))
            assertEquals(2, config.proxyLine)
            val frame = Bitmap.createBitmap(w, 790, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(frame))
            frame.recycle()
            bar.dismiss()
        }
    }

    private fun motionClock() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
    }

    private fun groupedList(size: Int, rtl: Boolean = false): RecyclerView {
        motionClock()
        open(true, w = if (rtl) 320 else 390, scale = if (rtl) 2f else 1f, rtl = rtl, dark = !rtl)
        bar.dismiss()
        val list = view(R.id.grouped_view) as RecyclerView
        val grid = GridLayoutManager(list.context, 6)
        val names = listOf("Teddy", "Automatic", "Fallback", "Empty")
        val adapter = GroupedProxyAdapter(config, names, -1, { g, n -> clicks += g to n },
            { g, n -> tests += g to n }, {}, {}, {})
        val selection = ProxyState("Zone 02")
        adapter.source(0).apply {
            selectable = true
            states = List(size) {
                val title = "Zone " + (it + 1).toString().padStart(2, '0')
                ProxyViewState(config, Proxy(title, title, "VLESS · TLS", "VLESS", it + 28, false),
                    selection, null)
            }
        }
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (adapter.isHeader(position)) 6
                else config.spanSize(list.width - list.paddingLeft - list.paddingRight)
        }
        list.layoutManager = grid
        list.itemAnimator = null
        list.adapter = adapter
        list.setPadding(12, 76, 12, 40)
        flush()
        return list
    }

    @Test fun unfoldingMovesFollowingGroupsWithoutMovingTheHeaderOrWarpingRows() {
        for (rtl in listOf(false, true)) {
            val list = groupedList(5, rtl)
            val groups = list.adapter as GroupedProxyAdapter
            fun header() = list.layoutManager!!.findViewByPosition(0) as ProxyGroupHeader
            fun arrow() = (header().getChildAt(0) as ViewGroup).getChildAt(3)
            fun next() = list.layoutManager!!.findViewByPosition(groups.headerPosition(1))!!.top
            val start = header().top
            val folded = next()
            val bitmap = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            for (opening in listOf(true, false)) {
                val positions = mutableListOf<Int>()
                val angles = mutableListOf<Float>()
                assertTrue(arrow().performClick())
                repeat(27) { step ->
                    flush(16)
                    assertEquals("header at step $step", start, header().top)
                    positions.add(next())
                    angles.add(arrow().rotation)
                    for (node in children(list).filterIsInstance<ProxyView>()) {
                        assertEquals(config.rowHeight, node.height)
                        if (node.hiddenTop > 0) assertEquals(header().bottom, node.top + node.hiddenTop)
                    }
                    bitmap.eraseColor(0)
                    screen.draw(Canvas(bitmap))
                    val center = bitmap.width / 2
                    if (next() == folded) assertNotEquals(config.groupSurface, bitmap.getPixel(list.paddingLeft + 6, next() - 7))
                    assertEquals(config.groupSurface, bitmap.getPixel(center, next() - 8))
                    assertNotEquals(config.groupSurface, bitmap.getPixel(center, next()))
                }
                assertNull(groups.unfold)
                assertTrue("positions $positions", positions.distinct().size >= 7)
                assertTrue("angles $angles", angles.any { it in 8f..82f })
                assertTrue("positions $positions", positions.zipWithNext().all { (a, b) -> if (opening) a <= b else a >= b })
                if (opening) {
                    assertEquals(9, groups.itemCount)
                    assertTrue(next() > folded)
                    assertEquals(90f, arrow().rotation, 0f)
                    val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
                    if (dir != null) {
                        val name = if (rtl) "proxy_light_rtl.png" else "proxy_dark_ltr.png"
                        java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    }
                } else {
                    assertEquals(4, groups.itemCount)
                    assertEquals(folded, next())
                    assertEquals(0f, arrow().rotation, 0f)
                }
            }
            bitmap.recycle()
        }
        assertTrue(clicks.isEmpty() && tests.isEmpty())
    }

    @Test fun longUnfoldStaysVirtualEvenWhenReversedScrolledOrPinned() {
        val list = groupedList(1200)
        val groups = list.adapter as GroupedProxyAdapter
        val grid = list.layoutManager as GridLayoutManager
        val max = (list.height / config.rowHeight + 1) * 2
        groups.toggle(0)
        repeat(4) { flush(16) }
        assertTrue(groups.itemCount in 5..max + 4)
        val mid = checkNotNull(groups.unfold).progress
        assertTrue("mid $mid", mid > 0f && mid < 1f)
        groups.toggle(0)
        assertEquals(mid, groups.unfold!!.progress, 0.0001f)
        repeat(3) { flush(16) }
        groups.toggle(0)
        repeat(27) {
            flush(16)
            assertTrue(list.childCount <= max + 4)
        }
        assertEquals(1204, groups.itemCount)
        assertEquals("Zone 01", (grid.findViewByPosition(1) as ProxyView).state!!.title)
        grid.scrollToPositionWithOffset(601, -14)
        flush()
        val pinned = ProxyGroupHeader(list.context, pinned = true)
        groups.bindHeader(pinned, 0)
        pinned.measure(View.MeasureSpec.makeMeasureSpec(list.width - 24, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        pinned.layout(0, 0, pinned.measuredWidth, pinned.measuredHeight)
        pinned.getChildAt(0).performClick()
        repeat(4) { flush(16) }
        assertTrue(groups.unfold!!.first >= 600)
        assertTrue((pinned.getChildAt(0) as ViewGroup).getChildAt(3).rotation in 1f..89f)
        assertTrue(children(list).filterIsInstance<ProxyView>().all { it.state!!.title.substringAfter(" ").toInt() > 600 })
        repeat(27) { flush(16) }
        assertEquals(4, groups.itemCount)
        assertEquals(list.paddingTop, grid.findViewByPosition(0)!!.top)
        groups.toggle(0)
        repeat(3) { flush(16) }
        list.smoothScrollBy(0, 120)
        repeat(4) { flush(16) }
        assertNull(groups.unfold)
        assertEquals(1204, groups.itemCount)
        assertTrue(clicks.isEmpty() && tests.isEmpty())
    }

    @Test fun zeroScaleEmptyGroupsAndSearchChangesCannotLeaveAPartialWindow() {
        val list = groupedList(300)
        val groups = list.adapter as GroupedProxyAdapter
        groups.toggle(3)
        assertNull(groups.unfold)
        val scale = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val resolver = activity.contentResolver
        val previous = android.provider.Settings.Global.getFloat(resolver, scale, 1f)
        try {
            android.provider.Settings.Global.putFloat(resolver, scale, 0f)
            groups.toggle(0)
            assertNull(groups.unfold)
            assertEquals(304, groups.itemCount)
            groups.toggle(0)
            assertEquals(4, groups.itemCount)
        } finally {
            android.provider.Settings.Global.putFloat(resolver, scale, previous)
        }
        open(true)
        input.setText("US")
        flush()
        val searching = (results.getChildAt(0) as RecyclerView).adapter as GroupedProxyAdapter
        searching.toggle(0)
        repeat(4) { flush(16) }
        assertNotNull(searching.unfold)
        input.setText("Frankfurt")
        flush(450)
        assertNull(searching.unfold)
        val cards = children(results).filterIsInstance<ProxyView>()
        assertTrue(cards.isNotEmpty() && cards.all { it.hiddenTop == 0 && it.state!!.title.startsWith("Frankfurt") })
        assertTrue(clicks.isEmpty() && tests.isEmpty())
    }
}

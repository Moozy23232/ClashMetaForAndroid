package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyPageFactory
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.adapter.SlidingPageAdapter
import com.google.android.material.tabs.TabLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w390dp-h820dp-mdpi")
class ProxyGroupPickerTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var anchor: ImageButton
    private lateinit var host: ProxyGroupHost
    private lateinit var tabs: TabLayout
    private lateinit var pager: ViewPager2
    private lateinit var picker: ProxyGroupPicker
    private lateinit var names: MutableList<String>
    private val reported = mutableListOf<Int>()
    private var clicks = 0

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        if (::picker.isInitialized) picker.dismiss()
        controller.pause().stop().destroy()
    }

    private fun frames(count: Int = 6) {
        repeat(count) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }
    }

    private fun color(index: Int) = 0xff203040.toInt() + 0x050103 * index

    private fun setup(count: Int = 31, initial: Int = 0, rtl: Boolean = false,
                      font: Float = 1f, delayed: Int = -1, dark: Boolean = true) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val info = activity.applicationInfo
        info.flags = info.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val config = Configuration(activity.resources.configuration).apply { fontScale = font }
        val base = activity.createConfigurationContext(config)
        val ctx = ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        names = MutableList(count) {
            when (it) {
                0 -> "Auto select"
                1 -> "Streaming"
                2 -> "🌏 " + "Long network · ".repeat(10) + " #3"
                3 -> "🌐 Global"
                4 -> "Backup"
                5 -> "Media"
                else -> "Region ${it + 1}"
            }
        }
        anchor = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_proxy_pick_group)
            contentDescription = ctx.getString(R.string.proxy_go_to_group)
            setBackgroundResource(R.drawable.bg_dash_toolbar_button)
        }
        tabs = TabLayout(ctx).apply { tabMode = TabLayout.MODE_SCROLLABLE }
        for (name in names) {
            val tab = tabs.newTab().setText(name)
            tab.customView = (LayoutInflater.from(ctx).inflate(R.layout.item_dash_tab, tabs, false)
                as TextView).apply { text = name }
            tabs.addTab(tab, false)
        }
        pager = ViewPager2(ctx).apply {
            adapter = object : SlidingPageAdapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = count
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                    object : RecyclerView.ViewHolder(View(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                        setOnClickListener { clicks++ }
                    }) {}
                override fun bindPage(holder: RecyclerView.ViewHolder, position: Int) {
                    holder.itemView.setBackgroundColor(color(position))
                }
            }
        }
        picker = ProxyGroupPicker(anchor, tabs, names)
        host = ProxyGroupHost(ctx).apply {
            addView(pager)
            if (count > 0) {
                bind(pager, tabs, initial) {
                    picker.selectionChanged(it)
                    reported.add(it)
                }
                for (i in names.indices) if (i != delayed) groupLoaded(i)
            }
        }
        activity.setContentView(LinearLayout(ctx).apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            addView(anchor, LinearLayout.LayoutParams(48, 48).apply {
                gravity = Gravity.END
                marginEnd = 58
            })
            addView(tabs, LinearLayout.LayoutParams(-1, 52))
            addView(host, LinearLayout.LayoutParams(-1, 180))
        })
        frames()
        reported.clear()
    }

    private fun open(): PopupWindow {
        assertTrue(anchor.performClick())
        frames()
        val window = ShadowApplication.getInstance().latestPopupWindow
        assertTrue(window.isShowing)
        return window
    }

    private fun PopupWindow.list() = contentView as RecyclerView
    private fun RecyclerView.row(index: Int): TextView =
        checkNotNull(findViewHolderForAdapterPosition(index)) { "missing row $index" }.itemView as TextView

    private fun RecyclerView.verifyCheck(selected: Int) {
        assertTrue(row(selected).isSelected)
        for (i in 0 until childCount) {
            val label = getChildAt(i) as TextView
            val checked = getChildAdapterPosition(label) == selected
            assertEquals(checked, label.isSelected)
            assertEquals(checked, label.compoundDrawablesRelative[2] != null)
            assertTrue(label.height >= 48)
        }
    }

    private fun <T : View> View.required(id: Int) = checkNotNull(findViewById<T>(id))

    private fun page(offline: Boolean, grouped: Boolean?, count: Int = 31,
                     font: Float = 1f, rtl: Boolean = false): Pair<ProxyDesign, UiStore> {
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = font
        })
        val ctx = ContextThemeWrapper(base, if (offline) R.style.AppThemeLight else R.style.AppThemeDark)
        val prefs = UiStore(ctx).apply {
            if (grouped != null) proxyGrouped = grouped
            proxyLastGroup = ""
        }
        val groups = List(count) { "Group ${it + 1}" }
        val design = ProxyDesign(ctx, null, groups, prefs, offline)
        design.setTabTitle()
        if (rtl) design.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        activity.setContentView(design.root)
        anchor = design.root.required(R.id.group_picker)
        tabs = design.root.required(R.id.tab_layout_view)
        host = design.root.required(R.id.group_host)
        pager = design.root.required(R.id.pages_view)
        names = groups.toMutableList()
        frames()
        return design to prefs
    }

    @Test @Config(qualifiers = "w320dp-h760dp-mdpi")
    fun pickerStaysOutsideTheScrollingStripAndRevealsBothEnds() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        fun location(v: View) = IntArray(2).also { v.getLocationInWindow(it) }
        for (rtl in listOf(false, true)) {
            val (design, prefs) = page(true, false, font = 2f, rtl = rtl)
            val root = design.root
            frames(24)
            val toolbar = root.required<View>(R.id.proxy_toolbar)
            assertNull(toolbar.findViewById<View>(R.id.group_picker))
            val strip = root.required<View>(R.id.group_strip)
            val start = location(anchor)
            val tab = location(tabs)
            assertEquals(48, anchor.width)
            assertEquals(48, anchor.height)
            assertEquals(tab[1] + tabs.height / 2, start[1] + anchor.height / 2)
            if (rtl) assertTrue(start[0] + anchor.width <= tab[0])
            else assertTrue(tab[0] + tabs.width <= start[0])
            assertTrue(tabs.isHorizontalFadingEdgeEnabled)
            assertTrue(tabs.horizontalFadingEdgeLength in 12..24)
            assertTrue("rtl=$rtl scrollX=${tabs.scrollX}", tabs.canScrollHorizontally(if (rtl) -1 else 1))
            assertFalse(tabs.canScrollHorizontally(if (rtl) 1 else -1))
            fun fullyVisible(position: Int) {
                val chip = tabs.getTabAt(position)!!.customView!!
                val bounds = Rect()
                assertTrue(chip.getGlobalVisibleRect(bounds))
                assertEquals(chip.width, bounds.width())
            }
            fullyVisible(0)
            host.groupLoaded(0)
            host.groupLoaded(15)
            tabs.getTabAt(15)!!.select()
            frames(36)
            assertEquals(15, pager.currentItem)
            val initial = open()
            initial.list().verifyCheck(15)
            if (android.os.Build.VERSION.SDK_INT == 35 && rtl) System.getProperty("cmfa.screenshotDir")?.let { dir ->
                val popup = checkNotNull(ShadowApplication.getInstance().latestPopupWindow)
                val popupView = checkNotNull(popup.contentView)
                val bg = popup.background
                val insets = Rect().also { bg?.getPadding(it) }
                val popupW = popup.width.takeIf { it > 0 } ?: (popupView.width + insets.left + insets.right)
                val popupH = popup.height.takeIf { it > 0 } ?: (popupView.height + insets.top + insets.bottom)
                val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(0xFFF7F2FA.toInt())
                root.draw(canvas)
                canvas.save()
                val anchorLoc = location(anchor)
                val rootLoc = location(root)
                val margin = (12 * root.resources.displayMetrics.density).toInt()
                val gap = (6 * root.resources.displayMetrics.density).toInt()
                val left = (anchorLoc[0] - rootLoc[0]).coerceIn(margin, (root.width - margin - popupW).coerceAtLeast(margin))
                val top = anchorLoc[1] - rootLoc[1] + anchor.height + gap
                canvas.translate(left.toFloat(), top.toFloat())
                bg?.apply {
                    setBounds(0, 0, popupW, popupH)
                    draw(canvas)
                }
                canvas.translate(insets.left.toFloat(), insets.top.toFloat())
                canvas.clipRect(
                    0,
                    0,
                    (popupW - insets.left - insets.right).coerceAtLeast(0),
                    (popupH - insets.top - insets.bottom).coerceAtLeast(0)
                )
                popupView.draw(canvas)
                canvas.restore()
                java.io.File(dir, "proxy_picker_light_large_rtl.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            initial.dismiss()
            frames()
            tabs.scrollBy(if (rtl) -80 else 80, 0)
            frames()
            val localY = (tab[1] - location(root)[1] + tabs.height / 2).toFloat()
            assertTrue(design.canConsumeHorizontalSwipe(tab[0] + 40f, localY, -20f))
            assertFalse(design.canConsumeHorizontalSwipe(start[0] + 20f, localY, -20f))
            assertArrayEquals(start, location(anchor))
            host.groupLoaded(30)
            val list = open().list()
            list.scrollToPosition(30)
            frames()
            list.row(30).performClick()
            frames(35)
            assertEquals(30, pager.currentItem)
            assertEquals("Group 31", prefs.proxyLastGroup)
            assertFalse(tabs.canScrollHorizontally(if (rtl) -1 else 1))
            fullyVisible(30)
            assertArrayEquals(start, location(anchor))
            assertEquals(tabs.height, strip.height)
            assertTrue(design.requests.tryReceive().isFailure)
        }
    }

    @Test fun stripOnlyFadesWhereThereIsMoreContent() {
        val (design, _) = page(false, false)
        val strip = design.root.required<View>(R.id.group_strip)
        val track = tabs.getChildAt(0) as ViewGroup
        // Keep real scroll metrics and substitute a solid band to measure just the edge alpha.
        track.setBackgroundColor(android.graphics.Color.RED)
        repeat(track.childCount) { track.getChildAt(it).visibility = View.INVISIBLE }
        val image = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val left = tabs.left + tabs.paddingLeft
        val right = tabs.right - tabs.paddingRight - 1
        fun alpha(x: Int) = android.graphics.Color.alpha(image.getPixel(x, strip.height / 2))
        fun checkEdges(leftFade: Boolean, rightFade: Boolean) {
            image.eraseColor(0)
            strip.draw(canvas)
            for ((edge, step, faded) in listOf(Triple(left, 1, leftFade), Triple(right, -1, rightFade))) {
                val inner = alpha(edge + 24 * step)
                assertEquals(255, inner)
                if (faded) {
                    assertTrue(alpha(edge) < alpha(edge + 9 * step))
                    assertTrue(alpha(edge + 9 * step) < inner)
                } else assertEquals(inner, alpha(edge))
            }
        }
        checkEdges(false, true)
        tabs.scrollTo(120, 0)
        checkEdges(true, true)
        tabs.scrollTo(track.width, 0)
        checkEdges(true, false)
        image.recycle()
    }

    @Test fun horizontalToolbarKeepsBatchTestAndOfflineNavigationReadOnly() {
        for (offline in listOf(false, true)) {
            val (design, prefs) = page(offline, false)
            assertEquals(offline, design.root.required<View>(R.id.offline_view).isShown)
            assertTrue(anchor.isShown)
            assertEquals(48, anchor.width)
            assertFalse(design.root.required<View>(R.id.url_test_view).isShown)
            val pending = open()
            assertTrue(design.closeSearch())
            assertFalse(pending.isShowing)
            host.groupLoaded(30)
            (pager.adapter as ProxyPageAdapter).states[30].bottom = true
            val list = open().list()
            list.scrollToPosition(30)
            frames()
            list.row(30).performClick()
            frames(32)
            assertEquals(30, pager.currentItem)
            assertEquals("Group 31", prefs.proxyLastGroup)
            assertTrue(design.requests.tryReceive().isFailure)
            val fab = design.root.required<View>(R.id.url_test_float_view)
            assertTrue(fab.isShown)
            fab.performClick()
            if (!offline) assertEquals(ProxyDesign.Request.UrlTest(30), design.requests.tryReceive().getOrNull())
            assertTrue(design.requests.tryReceive().isFailure)
        }
    }

    @Test fun freshInstallUsesVerticalGroupsAndExistingChoicesWinOnReopen() {
        val raw = activity.getSharedPreferences("ui", Activity.MODE_PRIVATE)
        raw.edit().remove("proxy_grouped").apply()
        val (first, prefs) = page(false, null, 4)
        assertTrue(prefs.proxyGrouped)
        assertFalse(raw.contains("proxy_grouped"))
        assertTrue(first.root.required<View>(R.id.grouped_view).isShown)
        assertFalse(anchor.isShown)

        raw.edit().putBoolean("proxy_grouped", false).apply()
        val (_, horizontal) = page(true, null, 31)
        assertFalse(horizontal.proxyGrouped)
        assertTrue(anchor.isShown)
        val popup = open()
        assertEquals(31, popup.list().adapter!!.itemCount)
        popup.dismiss()

        horizontal.proxyGrouped = true
        val (restored, saved) = page(true, null, 4)
        assertTrue(raw.getBoolean("proxy_grouped", false))
        assertTrue(saved.proxyGrouped)
        assertTrue(restored.root.required<View>(R.id.grouped_view).isShown)
        assertFalse(anchor.isShown)
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun offlineNoticeFitsScaledTextAndListStartsBelowTheHeader() {
        for (grouped in listOf(true, false)) {
            val (design, _) = page(true, grouped, font = 2f)
            val notice = design.root.required<TextView>(R.id.offline_view)
            assertTrue(notice.isShown)
            assertEquals(1, notice.lineCount)
            assertEquals(0, notice.layout.getEllipsisCount(0))
            assertTrue(notice.height >= notice.layout.height + notice.paddingTop + notice.paddingBottom)

            val list = if (grouped) design.root.required<RecyclerView>(R.id.grouped_view) else {
                val pages = pager.getChildAt(0) as RecyclerView
                (pages.findViewHolderForAdapterPosition(pager.currentItem) as ProxyPageFactory.Holder).recyclerView
            }
            val bounds = Rect()
            assertTrue(notice.getGlobalVisibleRect(bounds))
            assertEquals(notice.height, bounds.height())
            val origin = IntArray(2)
            list.getLocationOnScreen(origin)
            assertEquals(bounds.bottom, origin[1] + list.paddingTop)
        }
    }

    @Test fun groupedSingleAndEmptyToolbarsKeepTheirOriginalActions() {
        for ((size, grouped) in listOf(0 to false, 1 to false, 4 to true)) {
            val (design, _) = page(false, grouped, size)
            assertFalse(anchor.isShown)
            assertEquals(size > 0, design.root.required<View>(R.id.url_test_view).isShown)
            assertEquals(size == 1, design.root.required<View>(R.id.url_test_float_view).isShown)
            assertTrue(design.requests.tryReceive().isFailure)
        }
    }

    @Test fun distantChoiceUsesExactlyOneRealSlideAndRevealsTab() {
        setup()
        val list = open().list()
        assertEquals(31, list.adapter!!.itemCount)
        assertTrue(list.childCount in 1..8)
        list.verifyCheck(0)
        list.scrollToPosition(30)
        frames()
        list.row(30).performClick()
        assertFalse(picker.dismiss())
        val frame = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        var moving = false
        repeat(28) {
            frames(1)
            frame.eraseColor(0)
            host.draw(Canvas(frame))
            var destination = 0
            for (x in 0 until frame.width) {
                val pixel = frame.getPixel(x, 80)
                if (pixel == color(30)) destination++ else assertEquals(color(0), pixel)
            }
            if (destination in 1 until frame.width) moving = true
        }
        frame.recycle()
        assertTrue(moving)
        assertEquals(30, pager.currentItem)
        assertEquals(30, tabs.selectedTabPosition)
        assertTrue(tabs.getTabAt(30)!!.customView!!.getGlobalVisibleRect(Rect()))
        assertEquals(listOf(30), reported)
        assertEquals(0, clicks)
        val current = open().list()
        current.verifyCheck(30)
        current.row(30).performClick()
        frames()
        assertEquals(listOf(30), reported)
    }

    @Test fun selectedWhileOpenDelayedLoadAndNewChoiceWin() {
        setup(initial = 16, delayed = 30)
        val list = open().list()
        list.verifyCheck(16)
        tabs.getTabAt(4)!!.select()
        frames(25)
        list.verifyCheck(4)
        list.scrollToPosition(30)
        frames()
        list.row(30).performClick()
        frames()
        assertEquals(4, pager.currentItem)
        val next = open().list()
        next.verifyCheck(4)
        next.scrollToPosition(0)
        frames()
        next.row(0).performClick()
        host.groupLoaded(30)
        frames(28)
        assertEquals(listOf(4, 0), reported)
        assertEquals(0, pager.currentItem)
    }

    @Test fun removedRenamedOrDetachedGroupsCannotReceiveLateClicks() {
        setup()
        val old = open().list().row(1)
        names.removeAt(1)
        old.performClick()
        frames()
        assertFalse(picker.dismiss())
        assertTrue(reported.isEmpty())
        names.add(1, "Different")
        val renamed = open().list().row(1)
        renamed.performClick()
        assertTrue(reported.isEmpty())
        val pending = open().list().row(2)
        activity.setContentView(View(activity))
        frames()
        assertFalse(picker.dismiss())
        pending.performClick()
        assertTrue(reported.isEmpty())
        setup(count = 0)
        anchor.performClick()
        assertFalse(picker.dismiss())
    }

    @Test fun shortListAndBackDoNotChangeSelection() {
        setup(count = 2)
        val menu = open()
        assertTrue(menu.height in 96..140)
        val decor = menu.list().rootView
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        frames()
        assertFalse(menu.isShowing)
        assertEquals(0, pager.currentItem)
        assertTrue(reported.isEmpty())
    }

    @Test @Config(qualifiers = "w320dp-h600dp-mdpi")
    fun largeFontRtlAndLongNamesRemainBounded() {
        setup(initial = 2, font = 2f, rtl = true, dark = false)
        val menu = open()
        val area = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        assertTrue(menu.height <= area.height() / 2)
        assertTrue(menu.width <= area.width() - 24)
        val list = menu.list()
        assertEquals(View.LAYOUT_DIRECTION_RTL, list.layoutDirection)
        list.verifyCheck(2)
        val long = list.row(2)
        assertTrue(long.layout.getEllipsisCount(0) > 0)
        assertTrue(long.height >= long.lineHeight)
        assertEquals(names[2], long.text)
        assertTrue(list.layoutManager is LinearLayoutManager)
        list.scrollToPosition(30)
        frames()
        list.row(30).performClick()
        frames(28)
        assertEquals(30, pager.currentItem)
        assertTrue(tabs.getTabAt(30)!!.customView!!.getGlobalVisibleRect(Rect()))
    }
}

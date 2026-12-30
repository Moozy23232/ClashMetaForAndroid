package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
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
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private fun view(id: Int) = checkNotNull(screen.findViewById<View>(id))
    private fun children(v: View): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { children(v.getChildAt(it)) }
        else listOf(v)

    private fun flush() {
        shadowOf(Looper.getMainLooper()).idleFor(170, TimeUnit.MILLISECONDS)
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
        config = ProxyViewConfig(ctx, 2)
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
            flush()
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
}

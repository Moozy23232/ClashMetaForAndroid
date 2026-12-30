package com.github.kr328.clash.design.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyGroupHeader
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 35], qualifiers = "w320dp-h844dp-mdpi")
class ProxyCaptionTest {
    private fun context(scale: Float): Context {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.flags = app.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = app.createConfigurationContext(Configuration().apply { fontScale = scale })
        return ContextThemeWrapper(base, R.style.AppThemeDark)
    }

    private fun View.place(w: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), 0)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun ProxyView.image(model: ProxyViewState, w: Int): Bitmap {
        model.update(true)
        state = model
        place(w)
        return Bitmap.createBitmap(w, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    }

    @Test fun narrowHeadersMakeRoomForTheTitleAndKeepAllThreeActions() {
        for (dir in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            for (pinned in listOf(false, true)) {
                val header = ProxyGroupHeader(context(2f), pinned)
                header.layoutDirection = dir
                val actions = mutableListOf<String>()
                header.bind("Europe · Regional", "Paris 01", false, false,
                    { actions += "toggle" }, { actions += "locate" }, { actions += "test" })
                val row = header.getChildAt(0) as ViewGroup
                val lines = row.getChildAt(0) as ViewGroup
                val title = lines.getChildAt(0) as TextView
                val selection = lines.getChildAt(1) as TextView
                header.place(288)
                assertTrue(title.width >= row.width - row.paddingLeft - row.paddingRight)
                for (i in 1..3) {
                    val action = row.getChildAt(i)
                    assertTrue(action.width >= 48 && action.height >= 48)
                    assertTrue(action.top >= lines.top + title.bottom)
                    if (dir == View.LAYOUT_DIRECTION_RTL) assertTrue(action.right < lines.left + selection.left)
                    else assertTrue(action.left > lines.left + selection.right)
                    assertTrue(action.performClick())
                }
                assertEquals(listOf("locate", "test", "toggle"), actions)
                val selectedWidth = selection.width
                header.showActions(true, false)
                header.place(288)
                assertEquals(selectedWidth + 52, selection.width)
                header.showActions(false, false)
                header.place(288)
                assertTrue(selection.width > 180)
                header.showActions(true, true)
                header.place(688)
                assertTrue(title.width > 400)
                assertTrue(row.getChildAt(3).top < lines.top + title.bottom)
                header.place(288)
                assertTrue(selection.width < title.width)
            }
        }
    }

    @Test fun longCaptionsLeaveTheNumericLatencyPixelsUnchanged() {
        val ctx = context(2f)
        val config = ProxyViewConfig(ctx, 2)
        val view = ProxyView(ctx, config)
        val owner = ProxyState("")
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = config.delayTextSize
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        for (rtl in listOf(false, true)) for (ms in listOf(77, 4278, 65534)) {
            view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            fun render(type: String) = view.image(ProxyViewState(
                config, Proxy("A", "A", type, "VMess", ms, false), owner, null
            ), 288)
            val blank = render("")
            val full = render("VMess + WebSocket + TLS / 线路 / 🇨🇦")
            val slot = (paint.measureText("$ms ms") + config.layoutPadding + config.contentPadding +
                config.subtitleTextSize * 0.4f).toInt()
            val x = if (rtl) 0 else blank.width - slot
            fun segment(b: Bitmap) = Bitmap.createBitmap(b, x, 0, slot, b.height)
            assertFalse(blank.sameAs(full))
            assertTrue("rtl=$rtl ms=$ms", segment(blank).sameAs(segment(full)))
            assertTrue(view.createAccessibilityNodeInfo()?.contentDescription.toString().contains("线路"))
        }
    }

    @Test fun changingLinkedGroupBadgeTestAndColumnsMatchesANewHolder() {
        val ctx = context(1f)
        val config = ProxyViewConfig(ctx, 2)
        val owner = ProxyState("other")
        val link = ProxyState("Paris")
        val model = ProxyViewState(config,
            Proxy("Group ABCDEFGH", "Group", "", "Selector", 83, true), owner, link)
        val recycled = ProxyView(ctx, config)
        fun verify(width: Int) {
            val rebound = recycled.image(model, width)
            assertEquals(config.rowHeight, rebound.height)
            assertTrue(rebound.sameAs(ProxyView(ctx, config).image(model, width)))
        }
        verify(164)
        owner.now = model.proxy.name
        verify(164)
        link.now = "Tokyo · 01"
        verify(164)
        model.testing = true
        verify(164)
        config.proxyLine = 3
        verify(164)
        verify(104)
        model.testing = false
        verify(104)
        config.proxyLine = 1
        verify(288)
    }
}

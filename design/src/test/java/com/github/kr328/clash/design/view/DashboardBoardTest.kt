package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.util.resolveThemedColor
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class DashboardBoardTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @org.junit.After fun tearDown() { controller.pause().stop().destroy() }
    private lateinit var screen: View
    private lateinit var status: DashboardStatus
    private lateinit var widgets: DashboardWidgets
    private lateinit var list: RecyclerView
    private var saved = ""
    private var power = 0
    private var width = 360

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun child(id: Int) = checkNotNull(screen.findViewById<View>(id))
    private fun place() {
        repeat(3) {
            screen.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(850, View.MeasureSpec.EXACTLY))
            screen.layout(0, 0, width, 850)
        }
    }

    private fun setup(w: Int = 360, scale: Float = 1f, rtl: Boolean = false, dark: Boolean = true) {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        width = w
        val info = activity.applicationInfo
        info.flags = info.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        val ctx = ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        screen = LayoutInflater.from(ctx).inflate(R.layout.design_main, null)
        screen.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        status = DashboardStatus(child(R.id.status_card), { power++ }, {}, {})
        status.setRunning(true)
        status.setDuration(0L)
        status.setExit("2001:db8::1", false, "Mobile", "Good", "Example Network", 90, "CA")
        widgets = DashboardWidgets(screen, status, saved, { saved = it }, {}, {})
        list = child(R.id.dashboard_list) as RecyclerView
        activity.setContentView(FrameLayout(activity).apply { addView(screen, this@DashboardBoardTest.width, 850) })
        idle()
        place()
    }

    private fun tap(id: Int) {
        child(id).performClick()
        place()
    }

    private fun described(view: View, label: String): View? {
        if (view.contentDescription == label) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            described(view.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    private fun action(label: Int, key: DashboardWidget): View {
        val text = screen.context.getString(label, screen.context.getString(key.label))
        return checkNotNull(described(list, text)) { "Missing action: $text" }
    }

    @Test fun layoutRoundTripsAndRejectsMissingPower() {
        val defaults = DashboardLayout()
        assertEquals(defaults, DashboardLayout.decode("speed,groups|false|false"))
        assertEquals(defaults, defaults.remove(DashboardWidget.Status))
        assertEquals(defaults, defaults.move(0, -1))
        assertEquals(defaults, defaults.move(0, 5))
        assertEquals(defaults, defaults.add(DashboardWidget.Groups))
        val changed = defaults.move(0, 3).add(DashboardWidget.Memory).copy(showExit = false)
        assertEquals(changed, DashboardLayout.decode(changed.encode()))
        assertEquals(listOf(DashboardWidget.Status, DashboardWidget.Speed),
            DashboardLayout.decode("status,status,obsolete,speed|true|false").cards)
    }

    @Test fun saveCancelAddRemoveAndRestore() {
        setup()
        assertEquals(5, list.adapter!!.itemCount)
        tap(R.id.widget_edit)
        assertTrue(checkNotNull(described(list, screen.context.getString(R.string.widget_settings))).width >= 48)
        action(R.string.widget_remove, DashboardWidget.Speed).performClick()
        place()
        assertTrue(widgets.contains(DashboardWidget.Speed))
        assertTrue(widgets.cancel())
        place()
        assertEquals("", saved)
        assertFalse(widgets.cancel())
        tap(R.id.widget_edit)
        action(R.string.widget_remove, DashboardWidget.Speed).performClick()
        place()
        list.scrollToPosition(list.adapter!!.itemCount - 1)
        place()
        action(R.string.widget_add, DashboardWidget.Traffic).performClick()
        place()
        tap(R.id.widget_edit)
        assertFalse(widgets.contains(DashboardWidget.Speed))
        assertTrue(widgets.contains(DashboardWidget.Traffic))
        setup()
        assertTrue(widgets.contains(DashboardWidget.Traffic))
        tap(R.id.widget_edit)
        tap(R.id.widget_reset)
        tap(R.id.widget_cancel)
        assertTrue(widgets.contains(DashboardWidget.Traffic))
        tap(R.id.widget_edit)
        tap(R.id.widget_reset)
        tap(R.id.widget_edit)
        assertEquals(DashboardLayout(), DashboardLayout.decode(saved))
        assertEquals(0, power)
    }

    @Test fun longPressDragWithRealRecyclerAndPowerStillWorks() {
        setup()
        tap(R.id.widget_edit)
        idle(120)
        assertEquals(width, list.width)
        val first = list.getChildAt(0)
        val second = list.getChildAt(1)
        val cover = action(R.string.widget_reorder, DashboardWidget.Status)
        assertEquals(first.height, cover.height)
        val start = (first.top + first.bottom) / 2f
        val end = (second.top + second.bottom) / 2f + 36f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, list.width / 2f, y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, start)
        idle(650)
        assertTrue((first as SwayRow).held)
        assertEquals(0f, first.getChildAt(0).rotation)
        repeat(10) {
            send(MotionEvent.ACTION_MOVE, start + (end - start) * (it + 1) / 10)
            idle(20)
        }
        send(MotionEvent.ACTION_UP, end)
        idle(400)
        tap(R.id.widget_edit)
        assertEquals(DashboardLayout().move(0, 1), DashboardLayout.decode(saved))
        assertEquals(0, power)
        tap(R.id.power_button)
        assertEquals(1, power)
    }

    @Test fun hiddenExitAndDurationDoNotRemoveThePowerAction() {
        saved = DashboardLayout(cards = listOf(DashboardWidget.Status),
            showExit = false, showDuration = false).encode()
        setup()
        assertEquals(1, list.adapter!!.itemCount)
        assertFalse(widgets.exitVisible)
        assertFalse(widgets.durationVisible)
        for (id in listOf(R.id.exit_controls, R.id.exit_probe_badges, R.id.running_duration)) {
            assertEquals(View.GONE, child(id).visibility)
        }
        tap(R.id.widget_edit)
        tap(R.id.widget_reset)
        assertEquals(View.VISIBLE, child(R.id.exit_controls).visibility)
        tap(R.id.widget_cancel)
        assertEquals(View.GONE, child(R.id.exit_controls).visibility)
        tap(R.id.power_button)
        assertEquals(1, power)
    }

    @Test fun editingMovesOnlyVisibleSavedCardsAndStopsImmediately() {
        setup()
        val dashboard = list as DashboardList
        fun box(index: Int) = (list.getChildAt(index) as SwayRow).getChildAt(0)
        fun atRest() {
            for (i in 0 until list.childCount) {
                assertEquals(0f, box(i).rotation)
                assertEquals(0f, box(i).translationX)
                assertEquals(0f, box(i).translationY)
            }
        }
        fun moving() {
            val samples = mutableListOf<Float>()
            idle(32)
            repeat(18) {
                idle(16)
                samples.add(box(0).rotation)
                assertTrue(kotlin.math.abs(box(0).rotation) <= 0.431f)
                assertTrue(kotlin.math.abs(box(1).translationX) <= 0.101f)
                assertTrue(kotlin.math.abs(box(1).translationY) <= 0.101f)
                assertNotEquals(box(0).rotation, box(1).rotation)
                assertSame(box(1), action(R.string.widget_remove, DashboardWidget.Speed).parent)
            }
            assertTrue(samples.toString(), samples.min() < -0.25f && samples.max() > 0.25f)
        }
        atRest()
        tap(R.id.widget_edit)
        moving()
        dashboard.pageSelected = false
        atRest()
        idle(96)
        atRest()
        dashboard.pageSelected = true
        moving()
        list.scrollBy(0, 260)
        idle(32)
        for (i in 0 until list.childCount) {
            if (list.getChildAdapterPosition(list.getChildAt(i)) >= DashboardLayout.defaults.size)
                assertEquals(0f, box(i).rotation)
        }
        tap(R.id.widget_edit)
        atRest()
        list.scrollToPosition(0)
        place()
        tap(R.id.widget_edit)
        moving()
        tap(R.id.widget_cancel)
        atRest()
        val resolver = activity.contentResolver
        val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = android.provider.Settings.Global.getString(resolver, key)
        try {
            android.provider.Settings.Global.putFloat(resolver, key, 0f)
            tap(R.id.widget_edit)
            idle(96)
            atRest()
            android.provider.Settings.Global.putFloat(resolver, key, 1f)
            resolver.notifyChange(android.provider.Settings.Global.getUriFor(key), null)
            moving()
            android.provider.Settings.Global.putFloat(resolver, key, 0f)
            resolver.notifyChange(android.provider.Settings.Global.getUriFor(key), null)
            idle(32)
            atRest()
        } finally {
            android.provider.Settings.Global.putString(resolver, key, previous)
        }
        tap(R.id.widget_cancel)
        tap(R.id.widget_edit)
        idle(64)
        activity.setContentView(View(activity))
        atRest()
    }

    @Test fun powerAndProbeFramesNeverMoveTheNextCard() {
        for ((w, scale) in listOf(320 to 2f, 360 to 1f, 390 to 1f, 412 to 1.3f, 720 to 1f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                setup(w, scale, rtl, dark)
                val card = child(R.id.status_card)
                val button = child(R.id.power_button)
                val ctx = card.context
                val bottom = card.bottom
                val next = list.getChildAt(1).top
                fun verify(step: String) {
                    place()
                    val hint = "$w $scale $dark $rtl $step"
                    assertEquals(hint, bottom, card.bottom)
                    assertEquals(hint, next, list.getChildAt(1).top)
                    assertTrue(hint, button.left >= 0 && button.right <= card.width)
                    val occupied = android.graphics.Rect()
                    val target = android.graphics.Rect()
                    button.getDrawingRect(occupied)
                    (card as ViewGroup).offsetDescendantRectToMyCoords(button, occupied)
                    for (id in intArrayOf(R.id.status_heading, R.id.exit_controls, R.id.status_metrics)) {
                        val row = child(id)
                        row.getDrawingRect(target)
                        card.offsetDescendantRectToMyCoords(row, target)
                        assertFalse(hint, android.graphics.Rect.intersects(occupied, target))
                    }
                    val frame = Bitmap.createBitmap(w, 850, Bitmap.Config.ARGB_8888)
                    screen.draw(Canvas(frame))
                    assertNotEquals(0, frame.getPixel(w / 2, 130))
                    if (step == "running" || step == "idle" || step == "stopped") {
                        val disc = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
                        button.draw(Canvas(disc))
                        val sample = disc.getPixel(button.width * 7 / 10, button.height / 2)
                        val expected = if (step == "running") R.attr.dashCard else R.attr.dashAccent
                        assertEquals(hint, ctx.resolveThemedColor(expected), sample)
                        disc.recycle()
                    }
                    frame.recycle()
                }
                status.setRunning(false)
                status.setDuration(null)
                status.setExit(ctx.getString(R.string.exit_probe_system), false, null, null, null, null)
                repeat(31) { idle(16) }
                verify("idle")
                status.setExit("203.0.113.15", false, ctx.getString(R.string.exit_probe_hosting),
                    ctx.getString(R.string.exit_probe_quality_normal), "Example Network", 62, "JP")
                verify("system")
                button.performClick()
                verify("starting")
                status.setRunning(true)
                status.setExit(ctx.getString(R.string.exit_probe_checking), true, null, null, null, null)
                for (i in 0 until 5) {
                    repeat(7) { idle(16) }
                    verify("checking$i")
                }
                status.setDuration(SystemClock.elapsedRealtime() - 360010002L)
                status.setExit("2001:db8:aaaa:bbbb:cccc:dddd:eeee:1234", false,
                    ctx.getString(R.string.exit_probe_unknown), ctx.getString(R.string.exit_probe_quality_unknown),
                    "Long organization ".repeat(12), null)
                verify("unknown")
                status.setDuration(SystemClock.elapsedRealtime() - 3661000L)
                status.setExit("192.0.2.42", false, ctx.getString(R.string.exit_probe_mobile),
                    ctx.getString(R.string.exit_probe_quality_good), "Example Network", 85, "CA")
                verify("running")
                status.setExit(ctx.getString(R.string.exit_probe_failed), false, null, null, null, null)
                verify("failed")
                button.performClick()
                verify("stopping")
                status.setRunning(false)
                repeat(31) { idle(16) }
                verify("stopped")
            }
        }
    }

    @Test fun layoutsKeepStatusAndControlsReachable() {
        for ((w, scale) in listOf(320 to 2f, 360 to 1f, 412 to 1.3f, 720 to 1f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                setup(w, scale, rtl, dark)
                val power = child(R.id.power_button)
                assertTrue(power.height >= 48 && power.width >= 48)
                val first = list.getChildAt(0)
                assertTrue("width=$w scale=$scale first=${first.top} list=${list.top} padding=${list.paddingTop} header=${child(R.id.dash_header).height}",
                    first.top + list.top >= child(R.id.dash_header).height - 12)
                val card = child(R.id.status_card)
                assertTrue(card.width <= 560 && card.width <= w - 32)
                tap(R.id.widget_edit)
                assertTrue(child(R.id.widget_edit).width >= 48)
                assertTrue(child(R.id.widget_cancel).width >= 48)
                assertTrue(child(R.id.widget_reset).width >= 48)
                assertTrue(child(R.id.widget_edit).right <= (child(R.id.widget_edit).parent as View).width)
                assertTrue(action(R.string.widget_remove, DashboardWidget.Speed).height >= 48)
                val bitmap = Bitmap.createBitmap(w, 850, Bitmap.Config.ARGB_8888)
                screen.draw(Canvas(bitmap))
                assertNotEquals(0, bitmap.getPixel(w / 2, 120))
                bitmap.recycle()
                tap(R.id.widget_cancel)
                assertEquals(0, this.power)
            }
        }
    }

    @Test fun glowLeavesTheButtonButStaysInsideTheCardThenStops() {
        for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
            setup(390, 1f, rtl, dark)
            val card = child(R.id.status_card)
            val button = child(R.id.power_button) as StatusPowerButton
            val baseline = card.height
            val next = list.getChildAt(1).top
            fun shot(): Bitmap {
                val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
                card.draw(Canvas(bitmap))
                return bitmap
            }
            val cx = button.left + button.width / 2
            val cy = button.top + button.height / 2
            val edge = cy - button.height / 2 - 10
            status.setRunning(false, true)
            repeat(32) { idle(16) }
            val before = shot()
            val plain = before.getPixel(cx, edge)
            val accent = card.context.resolveThemedColor(R.attr.dashAccent)
            button.performClick()
            assertEquals(true, status.pendingTarget)
            assertFalse(button.transitioning)
            assertEquals(plain, shot().getPixel(cx, edge))
            status.setRunning(false, finished = true)
            assertNull(status.pendingTarget)
            assertFalse(button.transitioning)
            assertEquals(plain, shot().getPixel(cx, edge))
            button.performClick()
            status.setRunning(true)
            assertTrue(button.transitioning)
            val surround = Bitmap.createBitmap(card.width + 16, card.height + 16, Bitmap.Config.ARGB_8888)
            val outer = Canvas(surround).apply { translate(8f, 8f) }
            for (i in 0..46) {
                idle(16)
                val frame = shot()
                surround.eraseColor(0)
                card.draw(outer)
                for (x in 0 until card.width step 7) {
                    assertEquals(0, surround.getPixel(x + 8, 7))
                    assertEquals(0, surround.getPixel(x + 8, card.height + 8))
                }
                for (y in 0 until card.height step 7) {
                    assertEquals(0, surround.getPixel(7, y + 8))
                    assertEquals(0, surround.getPixel(card.width + 8, y + 8))
                }
                assertEquals(baseline, card.height)
                assertEquals(next, list.getChildAt(1).top)
                assertEquals(0, frame.getPixel(0, 0))
                assertEquals(0, frame.getPixel(frame.width - 1, 0))
                assertEquals(0, frame.getPixel(frame.width - 1, frame.height - 1))
                frame.recycle()
            }
            assertFalse(button.transitioning)
            surround.recycle()
            val after = shot()
            assertNotEquals(plain, after.getPixel(cx, edge))
            var spill = 0
            for (y in 0 until card.height) for (x in 0 until card.width) {
                if ((x < button.left || x >= button.right || y < button.top || y >= button.bottom) &&
                    after.getPixel(x, y) == accent) spill++
            }
            assertTrue("ring confined to button for $dark $rtl", spill > 8)
            status.setRunning(false, true)
            for (closing in 0..30) {
                idle(16)
                assertEquals(baseline, card.height)
                assertEquals(next, list.getChildAt(1).top)
                if (closing == 24) assertTrue(button.transitioning)
            }
            val stopped = shot()
            assertEquals(plain, stopped.getPixel(cx, edge))
            assertFalse(button.transitioning)
            status.setRunning(true)
            idle(32)
            (list as DashboardList).pageSelected = false
            assertFalse(button.transitioning)
            status.setRunning(false)
            assertFalse(button.transitioning)
            assertEquals(plain, shot().getPixel(cx, edge))
            (list as DashboardList).pageSelected = true
            val resolver = card.context.contentResolver
            val scale = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
            val old = android.provider.Settings.Global.getFloat(resolver, scale, 1f)
            try {
                android.provider.Settings.Global.putFloat(resolver, scale, 0f)
                status.setRunning(true)
                assertFalse(button.transitioning)
                assertNotEquals(plain, shot().getPixel(cx, edge))
            } finally {
                android.provider.Settings.Global.putFloat(resolver, scale, old)
            }
            before.recycle()
            after.recycle()
            stopped.recycle()
        }
    }

    @Test fun smallLabelsMeetContrastInEachTheme() {
        for (dark in listOf(true, false)) {
            setup(dark = dark)
            val ctx = screen.context
            fun pair(ink: Int, fill: Int) {
                val fg = ctx.resolveThemedColor(ink)
                val bg = androidx.core.graphics.ColorUtils.compositeColors(ctx.resolveThemedColor(fill),
                    ctx.resolveThemedColor(R.attr.dashCard))
                val ratio = androidx.core.graphics.ColorUtils.calculateContrast(fg, bg)
                assertTrue("contrast $dark $ink $fill $ratio", ratio >= 4.5)
            }
            val selection = ProxyState("")
            val node = ProxyViewState(ProxyViewConfig(ctx, 2),
                Proxy("Test", "Test", "TLS", "VLESS", 50, false), selection, null)
            node.update(true)
            for (target in listOf("Test", "")) {
                selection.now = target
                repeat(22) {
                    idle(16)
                    node.update(false)
                    val ratio = androidx.core.graphics.ColorUtils.calculateContrast(node.controls, node.background)
                    assertTrue("node ink $dark $target $it $ratio", ratio >= 4.5)
                }
                assertEquals(target.isNotEmpty(), node.selected)
            }
            pair(R.attr.dashOnAccentColor, R.attr.dashAccent)
            pair(R.attr.dashOnSuccessFill, R.attr.dashSuccessFill)
            pair(R.attr.dashAccentInk, R.attr.dashNavSelected)
            for (surface in listOf(R.attr.dashCard, R.attr.dashCardInner, R.attr.dashNodeSurface)) {
                for (ink in listOf(R.attr.dashTextPrimary, R.attr.dashTextSecondary, R.attr.dashDelayGood,
                    R.attr.dashDelayWarn, R.attr.dashDelayBad)) pair(ink, surface)
            }
        }
    }
}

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
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.util.applyDashHeaderScrim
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

    @org.junit.After fun tearDown() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        controller.pause().stop().destroy()
    }
    private lateinit var screen: View
    private lateinit var status: DashboardStatus
    private lateinit var widgets: DashboardWidgets
    private lateinit var list: RecyclerView
    private var saved = ""
    private var power = 0
    private var lifecycleHost: Activity? = null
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
        val host = lifecycleHost?.let { ContextThemeWrapper(it, R.style.AppThemeLight) } ?: ctx
        screen = LayoutInflater.from(host).inflate(R.layout.design_main, null)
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

    @Test fun outerElevationRespectsEditControlsAndKeepsTheFlagAndRowsInPlace() {
        for (dark in listOf(false, true)) {
            setup(390, dark = dark)
            val ids = listOf(R.id.status_card, R.id.speed_card, R.id.mode_card, R.id.profile_card)
            val cards = ids.map(::child)
            fun bounds() = cards.map { card ->
                val point = IntArray(2)
                card.getLocationInWindow(point)
                listOf(point[0], point[1], card.width, card.height)
            }
            val original = bounds()
            assertFalse(list.clipChildren)
            assertTrue((list.parent as ViewGroup).clipToPadding)
            val depth = (if (dark) 5f else 4f) * screen.resources.displayMetrics.density
            for (card in cards) {
                assertEquals(depth, card.elevation, 0f)
                assertEquals(View.LAYER_TYPE_NONE, card.layerType)
                assertFalse((card.parent.parent as ViewGroup).clipChildren)
            }
            assertEquals(0f, (child(R.id.speed_tiles) as ViewGroup).getChildAt(0).elevation, 0f)
            val flag = child(R.id.exit_probe_refresh)
            val oval = android.graphics.Outline()
            flag.outlineProvider.getOutline(flag, oval)
            val rect = android.graphics.Rect()
            assertTrue(oval.getRect(rect))
            assertEquals(rect.width(), rect.height())
            assertEquals(flag.width / 2, rect.centerX())
            assertEquals(flag.height / 2, rect.centerY())
            assertEquals(flag.width * 0.86f, rect.width().toFloat(), 1.1f)
            assertTrue(flag.elevation > 0f && flag.elevation < depth)
            assertFalse(flag.clipToOutline)

            tap(R.id.widget_edit)
            assertTrue(cards.all { it.elevation == 0f })
            assertEquals(original, bounds())
            tap(R.id.widget_cancel)
            assertTrue(cards.all { it.elevation == depth })
            assertEquals(original, bounds())
        }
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
            val surface = card.context.resolveThemedColor(R.attr.dashCard)
            val halo = before.getPixel(cx, cy - (button.width * 0.46f).toInt() - 5)
            val contrast = if (dark) android.graphics.Color.red(halo) - android.graphics.Color.red(surface)
                else android.graphics.Color.green(surface) - android.graphics.Color.green(halo)
            assertTrue("halo difference $contrast", contrast in (if (dark) 27..42 else 17..28))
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

    @Test fun tiltedGlobeTurnsFromRightToLeftWithoutTransparentCuts() {
        val before = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val after = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        ink.color = android.graphics.Color.RED
        Canvas(before).drawCircle(72f, 72f, 71.5f, ink)
        ink.color = android.graphics.Color.BLUE
        Canvas(after).drawCircle(72f, 72f, 71.5f, ink)
        val globe = DashboardGlobe()
        val frame = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame).apply { translate(72f, 72f) }
        fun color(x: Int, y: Int = 72) = frame.getPixel(x, y)
        var both = false
        for (time in 0L..1008L step 16) {
            frame.eraseColor(0)
            globe.draw(canvas, before, after, 60f, time)
            assertEquals(0, color(0, 0))
            for (x in 22..122 step 3) for (y in 22..122 step 3) {
                if ((x - 72) * (x - 72) + (y - 72) * (y - 72) < 50 * 50)
                    assertTrue("hole at $x/$y @ $time", android.graphics.Color.alpha(color(x, y)) > 245)
            }
            fun red(x: Int) = android.graphics.Color.red(color(x)) > android.graphics.Color.blue(color(x))
            if (time < 80) assertTrue(red(47) && red(97))
            if (red(47) && !red(97)) both = true
            if (time > 850) assertTrue(!red(47) && !red(97))
        }
        assertTrue(both)
        before.recycle()
        after.recycle()
        frame.recycle()
    }

    @Test fun sameStatusDoesNotRewriteFieldsAndRealStateChangesRemainVisible() {
        setup(390)
        fun text(id: Int) = child(id) as android.widget.TextView
        val time = text(R.id.running_duration)
        val label = text(R.id.service_status)
        val quality = text(R.id.exit_probe_quality)
        val flag = child(R.id.exit_probe_refresh) as ExitFlag
        val row = child(R.id.exit_probe_row)
        val details = child(R.id.exit_probe_info)
        val powerButton = child(R.id.power_button)
        assertNotNull(CountryFlag.read(screen.context, "JP"))
        fun result(score: Int = 90) = status.setExit(
            "192.0.2.1", false, "Mobile", "Good", "Example", score, "JP"
        )
        val start = SystemClock.elapsedRealtime()
        status.setDuration(start)
        result()
        val badge = label.background
        val previous = quality.background
        val description = details.contentDescription
        var writes = 0
        for (field in listOf(label, time, quality, text(R.id.exit_probe_title), text(R.id.exit_probe_org),
            text(R.id.exit_probe_type))) field.doAfterTextChanged { writes++ }
        repeat(24) {
            status.setRunning(true)
            status.setDuration(start)
            result()
        }
        assertSame(badge, label.background)
        assertSame(previous, quality.background)
        assertEquals(0, writes)
        assertEquals("00:00:00", time.text.toString())
        idle(1010)
        status.setDuration(start)
        assertEquals(1, writes)
        assertEquals("00:00:01", time.text.toString())
        status.setVisibility(exit = true, elapsed = false)
        idle(1010)
        status.setDuration(start)
        assertEquals(1, writes)
        status.setVisibility(exit = true, elapsed = true)
        assertEquals("00:00:02", time.text.toString())

        result(score = 45)
        assertNotSame(previous, quality.background)
        status.setExit("—", false, null, null, null, null, holdCountry = true)
        assertEquals("JP", flag.shown)
        status.setExit("—", false, null, null, null, null, holdCountry = false)
        assertNull(flag.shown)
        status.setExit("Loading", true, null, null, null, null)
        assertFalse(row.isEnabled)
        result()
        assertTrue(row.isEnabled)
        powerButton.performClick()
        assertFalse(powerButton.isEnabled)
        status.setRunning(true)
        assertFalse(powerButton.isEnabled)
        status.setRunning(true, finished = true)
        assertTrue(powerButton.isEnabled)
        assertEquals(screen.context.getString(R.string.running), label.text.toString())
        status.setRunning(false)
        result()
        assertNotEquals(description, details.contentDescription)
        assertEquals("—", time.text.toString())
        status.setRunning(true)
        status.setDuration(start - 360_000_000L)
        assertEquals("100:00:02", time.text.toString())
    }

    @Test fun liveRimAndFlagRespectConfirmedStateVisibilityAndMotionSettings() {
        setup(390)
        val card = child(R.id.status_card)
        val button = child(R.id.power_button) as StatusPowerButton
        val flag = child(R.id.exit_probe_refresh) as ExitFlag
        val board = list as DashboardList
        val baseline = card.height
        val next = board.getChildAt(1).top
        for (code in listOf("JP", "BR", "DE")) assertNotNull(CountryFlag.read(screen.context, code))
        fun show(code: String) = status.setExit("192.0.2.4", false, "Mobile", "Good", "Example", 88, code)
        fun capture(): Bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also {
            card.draw(Canvas(it))
        }
        status.setExit("—", false, null, null, null, null)
        show("JP")
        place()
        val before = capture()
        val oldPhase = button.rotationPhase
        assertTrue(button.rotating)
        repeat(16) { idle(16) }
        val after = capture()
        assertNotEquals(oldPhase, button.rotationPhase)
        val cx = button.left + button.width / 2
        val cy = button.top + button.height / 2
        var changes = 0
        for (x in 0 until card.width) for (y in 0 until card.height) {
            if (before.getPixel(x, y) != after.getPixel(x, y)) {
                val r = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                assertTrue("only the outer ring rotates", r in 38 * 38..58 * 58)
                changes++
            }
        }
        assertTrue(changes > 10)
        before.recycle()
        after.recycle()
        status.setExit("—", false, null, null, null, null, holdCountry = true)
        status.setExit("Loading", true, null, null, null, null)
        assertTrue(flag.spinning)
        assertEquals("JP", flag.shown)
        show("BR")
        assertTrue(flag.turning)
        assertFalse(flag.spinning)
        for (i in 0..68) {
            idle(16)
            assertEquals(baseline, card.height)
            assertEquals(next, board.getChildAt(1).top)
            val frame = capture()
            frame.recycle()
        }
        assertEquals("BR", flag.shown)
        show("BR")
        assertFalse(flag.turning)
        show("JP")
        idle(128)
        show("DE")
        repeat(137) { idle(16) }
        assertEquals("DE", flag.shown)
        assertFalse(flag.turning)
        capture().recycle()
        show("JP")
        board.pageSelected = false
        assertFalse(button.rotating || flag.turning || flag.spinning)
        assertEquals("JP", flag.shown)
        val paused = button.rotationPhase
        idle(300)
        assertEquals(paused, button.rotationPhase)
        board.pageSelected = true
        assertTrue(button.rotating)
        val resolver = screen.context.contentResolver
        val scale = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val old = android.provider.Settings.Global.getFloat(resolver, scale, 1f)
        try {
            android.provider.Settings.Global.putFloat(resolver, scale, 0f)
            idle(64)
            show("BR")
            assertFalse(button.rotating || flag.turning || flag.spinning)
            assertEquals("BR", flag.shown)
        } finally {
            android.provider.Settings.Global.putFloat(resolver, scale, old)
            idle(64)
        }
        status.setRunning(false, finished = true)
        assertFalse(button.rotating)
        status.setRunning(true, finished = true)
        assertTrue(button.rotating)
        screen.visibility = View.GONE
        assertFalse(button.rotating)
        screen.visibility = View.VISIBLE
        place()
        assertTrue(button.rotating)
        activity.setContentView(View(activity))
        assertFalse(button.rotating || flag.turning || flag.spinning)
    }

    @Test fun clocksStopOnPauseAndWhenTheStatusCardScrollsAway() {
        val owner = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        lifecycleHost = owner.get()
        saved = DashboardLayout(cards = DashboardWidget.entries.toList()).encode()
        setup(320, scale = 1.5f, dark = false)
        val button = child(R.id.power_button) as StatusPowerButton
        val flag = child(R.id.exit_probe_refresh) as ExitFlag
        status.setExit("…", true, null, null, null, null)
        assertTrue(button.rotating && flag.spinning)
        owner.pause()
        assertFalse(button.rotating || flag.spinning)
        val phase = button.rotationPhase
        idle(400)
        assertEquals(phase, button.rotationPhase)
        owner.resume()
        assertTrue(button.rotating && flag.spinning)
        list.scrollBy(0, 3000)
        idle()
        assertFalse(button.rotating || flag.spinning)
        list.scrollToPosition(0)
        idle()
        place()
        assertTrue(button.rotating && flag.spinning)
        owner.pause().stop().destroy()
        assertFalse(button.rotating || flag.spinning)
    }

    @Test fun outboundGrowsAboveTheAdjacentCellsAndSpringsBackWithoutMovingItsHitArea() {
        for ((size, font, rtl) in listOf(Triple(390, 1f, false), Triple(320, 2f, true),
            Triple(720, 1.3f, false))) {
            saved = DashboardLayout(cards = listOf(DashboardWidget.Status, DashboardWidget.Outbound)).encode()
            setup(size, scale = font, rtl = rtl, dark = !rtl)
            val group = child(R.id.outbound_modes) as DashboardModeGroup
            val card = child(R.id.mode_card)
            val middle = child(R.id.segment_global)
            val accent = card.context.resolveThemedColor(R.attr.dashAccent)
            var clicks = 0
            middle.setOnClickListener { clicks++ }
            group.showMode(middle.id)
            val bounds = listOf(middle.left, middle.right, middle.top, middle.bottom)
            val cx = middle.left + middle.width / 2f
            val cy = middle.top + middle.height / 2f
            var down = 0L
            fun event(action: Int, x: Float = 0f, y: Float = 0f) {
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) down = now
                val touch = MotionEvent.obtain(down, now, action, cx + x, cy + y, 0)
                group.dispatchTouchEvent(touch)
                touch.recycle()
            }
            fun measureFill(): IntRange {
                assertEquals(bounds, listOf(middle.left, middle.right, middle.top, middle.bottom))
                assertTrue(middle.matrix.isIdentity)
                val image = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
                card.draw(Canvas(image))
                val y = group.top + cy.toInt()
                val left = (0 until card.width).first { image.getPixel(it, y) == accent }
                val right = (card.width - 1 downTo 0).first { image.getPixel(it, y) == accent }
                image.recycle()
                return left..right
            }
            val original = measureFill()
            event(MotionEvent.ACTION_DOWN)
            repeat(14) { idle(16) }
            val lifted = measureFill()
            assertTrue(lifted.first <= original.first - 6 && lifted.last >= original.last + 6)
            event(MotionEvent.ACTION_MOVE, 70f, -4f)
            repeat(9) { idle(16) }
            val pulled = measureFill()
            assertTrue(pulled.last > lifted.last + 4)
            assertTrue(pulled.last - original.last <= minOf(middle.width, middle.height) * 7f / 32 * 1.4f + 10)
            event(MotionEvent.ACTION_MOVE, -70f, 4f)
            repeat(9) { idle(16) }
            assertTrue(measureFill().first < lifted.first - 4)
            event(MotionEvent.ACTION_UP, -70f, 4f)
            repeat(65) { idle(16) }
            assertEquals(original, measureFill())
            assertFalse(group.ticking)
            assertEquals(0, clicks)
            event(MotionEvent.ACTION_DOWN)
            event(MotionEvent.ACTION_UP)
            var maximum = 0
            repeat(19) {
                idle(16)
                val range = measureFill()
                maximum = maxOf(maximum, range.last - range.first)
            }
            assertEquals(1, clicks)
            assertTrue(maximum >= original.last - original.first + 13)
            repeat(60) { idle(16) }
            assertEquals(original, measureFill())
            assertFalse(group.ticking)
            event(MotionEvent.ACTION_DOWN)
            repeat(6) { idle(16) }
            event(MotionEvent.ACTION_CANCEL)
            repeat(65) { idle(16) }
            assertFalse(group.ticking)
            assertEquals(1, clicks)
            assertEquals(original, measureFill())
            event(MotionEvent.ACTION_DOWN)
            (list as DashboardList).pageSelected = false
            event(MotionEvent.ACTION_UP)
            idle()
            assertEquals(1, clicks)
            assertFalse(group.ticking)
            assertEquals(original, measureFill())
            (list as DashboardList).pageSelected = true
            val resolver = group.context.contentResolver
            val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
            val previous = android.provider.Settings.Global.getFloat(resolver, key, 1f)
            try {
                android.provider.Settings.Global.putFloat(resolver, key, 0f)
                event(MotionEvent.ACTION_DOWN)
                idle(160)
                assertEquals(original, measureFill())
                event(MotionEvent.ACTION_UP)
                idle()
                assertEquals(2, clicks)
                assertFalse(group.ticking)
                group.showMode(R.id.segment_direct)
                assertTrue(child(R.id.segment_direct).isSelected)
                assertFalse(group.ticking)
            } finally {
                android.provider.Settings.Global.putFloat(resolver, key, previous)
            }
        }
    }

    @Test fun outboundLetsVerticalScrollingCancelTheModeRequest() {
        val cards = DashboardWidget.entries.toMutableList()
        cards.remove(DashboardWidget.Outbound)
        cards.add(1, DashboardWidget.Outbound)
        saved = DashboardLayout(cards = cards).encode()
        setup(340, scale = 1.4f)
        val group = child(R.id.outbound_modes) as DashboardModeGroup
        val middle = child(R.id.segment_global)
        val rule = child(R.id.segment_rule)
        var sent = 0
        middle.setOnClickListener { sent++ }
        group.showMode(rule.id)
        val point = android.graphics.Rect()
        middle.getDrawingRect(point)
        list.offsetDescendantRectToMyCoords(middle, point)
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, dy: Float) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                point.exactCenterX(), point.exactCenterY() + dy, 0)
            list.dispatchTouchEvent(e)
            e.recycle()
            idle(16)
        }
        assertTrue(list.canScrollVertically(1))
        val previous = list.computeVerticalScrollOffset()
        event(MotionEvent.ACTION_DOWN, 0f)
        assertTrue(group.ticking)
        for (i in 1..10) {
            event(MotionEvent.ACTION_MOVE, i * -16f)
            if (i >= 3) assertTrue(group.followsScroll)
        }
        repeat(55) { idle(16) }
        assertTrue(group.followsScroll)
        assertEquals(1f, child(R.id.mode_card).scaleX, 0f)
        event(MotionEvent.ACTION_UP, -160f)
        assertFalse(group.followsScroll)
        list.stopScroll()
        repeat(22) { idle(16) }
        assertTrue(list.computeVerticalScrollOffset() > previous)
        assertFalse(group.ticking)
        assertTrue(rule.isSelected)
        assertEquals(0, sent)
    }

    private var downTime = 0L
    private fun surfaceTouch(target: View, action: Int, dy: Float = 0f, title: Boolean = true) {
        val bounds = android.graphics.Rect()
        target.getDrawingRect(bounds)
        list.offsetDescendantRectToMyCoords(target, bounds)
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val touch = MotionEvent.obtain(downTime, now, action,
            if (title) bounds.left + 37f else bounds.exactCenterX(),
            (if (title) bounds.top + 24f else bounds.exactCenterY()) + dy, 0)
        try { list.dispatchTouchEvent(touch) } finally { touch.recycle() }
    }

    @Test fun passiveSurfacesReboundWithoutClickActionsOrMovingTheNextRow() {
        saved = DashboardLayout(cards = listOf(DashboardWidget.Status, DashboardWidget.Speed,
            DashboardWidget.Outbound)).encode()
        for (rtl in listOf(false, true)) {
            setup(390, rtl = rtl, dark = !rtl)
            for (id in listOf(R.id.status_card, R.id.speed_card, R.id.mode_card)) {
                val card = child(id)
                assertFalse(card.isClickable)
                assertFalse(card.hasOnClickListeners())
                val frame = card.parent as View
                val anchor = list.getChildAt(1).top
                val height = card.height
                val original = card.importantForAccessibility
                surfaceTouch(card, MotionEvent.ACTION_DOWN)
                repeat(12) { idle(16) }
                assertEquals("title $id", 0.975f, card.scaleX, 0.002f)
                assertEquals(card.scaleX, card.scaleY, 0f)
                assertEquals(1f, frame.scaleX, 0f)
                assertEquals(height, card.height)
                assertEquals(anchor, list.getChildAt(1).top)
                surfaceTouch(card, MotionEvent.ACTION_UP)
                repeat(22) { idle(16) }
                assertEquals(1f, card.scaleX, 0f)
                // A quick tap in the empty margin still gets the full spring.
                repeat(3) {
                    surfaceTouch(card, MotionEvent.ACTION_DOWN, -12f)
                    surfaceTouch(card, MotionEvent.ACTION_UP, -12f)
                    idle(16)
                }
                var min = 1f
                repeat(28) { idle(16); min = minOf(min, card.scaleX) }
                assertTrue(min < 0.99f)
                assertEquals(1f, card.scaleX, 0f)
                assertEquals(original, card.importantForAccessibility)
                assertFalse(card.isClickable)
                assertFalse(frame.isClickable)
            }
            assertEquals(0, power)
        }
    }

    @Test fun passivePressYieldsToInnerControlsScrollCancellationAndEditor() {
        val cards = DashboardWidget.entries.toMutableList()
        cards.remove(DashboardWidget.Outbound)
        cards.add(1, DashboardWidget.Outbound)
        saved = DashboardLayout(cards = cards).encode()
        setup(360)
        val card = child(R.id.status_card)
        val mode = child(R.id.mode_card)
        val button = child(R.id.power_button)
        val global = child(R.id.segment_global)
        var clicks = 0
        global.setOnClickListener { clicks++ }
        for ((target, parent) in listOf(button to card, global to mode)) {
            surfaceTouch(target, MotionEvent.ACTION_DOWN, title = false)
            repeat(9) { idle(16) }
            assertEquals(1f, parent.scaleX, 0f)
            surfaceTouch(target, MotionEvent.ACTION_UP, title = false)
            idle()
        }
        assertEquals(1, clicks)
        assertEquals(1, power)
        fun hold() {
            surfaceTouch(card, MotionEvent.ACTION_DOWN)
            repeat(10) { idle(16) }
            assertTrue(card.scaleX < 0.99f)
        }
        hold()
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        assertEquals(1f, card.scaleX, 0f)
        hold()
        (list as DashboardList).pageSelected = false
        assertEquals(1f, card.scaleX, 0f)
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        (list as DashboardList).pageSelected = true
        hold()
        tap(R.id.widget_edit)
        assertEquals(1f, card.scaleX, 0f)
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        tap(R.id.widget_cancel)
        hold()
        surfaceTouch(card, MotionEvent.ACTION_MOVE, -24f)
        assertEquals(0.975f, card.scaleX, 0.001f)
        surfaceTouch(card, MotionEvent.ACTION_MOVE, -130f)
        assertEquals(0.975f, card.scaleX, 0.001f)
        list.stopScroll()
        assertTrue(list.computeVerticalScrollOffset() > 0)
        list.scrollToPosition(0)
        idle()
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        hold()
        list.scrollToPosition(cards.lastIndex)
        idle()
        assertEquals(1f, card.scaleX, 0f)
        assertEquals(1, power)
        assertEquals(1, clicks)
    }

    @Test fun cornersStayPressedWhileTheListScrollsAndOnlyReboundAfterUp() {
        for ((id, key) in listOf(R.id.speed_card to DashboardWidget.Speed,
            R.id.mode_card to DashboardWidget.Outbound, R.id.profile_card to DashboardWidget.Profile)) {
            val items = DashboardWidget.entries.toMutableList()
            items.remove(key)
            items.add(1, key)
            saved = DashboardLayout(cards = items).encode()
            setup(320, 2f, rtl = id == R.id.mode_card)
            val card = child(id)
            var actions = 0
            if (id == R.id.profile_card) card.setOnClickListener { actions++ }
            val rect = android.graphics.Rect()
            card.getDrawingRect(rect)
            list.offsetDescendantRectToMyCoords(card, rect)
            val time = SystemClock.uptimeMillis()
            val before = list.computeVerticalScrollOffset()
            fun drag(action: Int, delta: Float) {
                // The same finger stays on the top margin while the list moves.
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                    rect.right - 34f, rect.top + 7f + delta, 0)
                try { list.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            drag(MotionEvent.ACTION_DOWN, 0f)
            assertTrue("immediate press $id", card.scaleX < 1f)
            repeat(10) {
                drag(MotionEvent.ACTION_MOVE, (it + 1) * -10f)
                idle(16)
                assertTrue("held $id", card.scaleX < 1f)
            }
            repeat(12) { idle(16) }
            assertEquals(0.975f, card.scaleX, 0.001f)
            assertTrue(list.computeVerticalScrollOffset() > before)
            drag(MotionEvent.ACTION_UP, -100f)
            list.stopScroll()
            var peak = 1f
            repeat(22) { idle(16); peak = maxOf(peak, card.scaleX) }
            assertTrue("bounded overshoot $id", peak > 1.002f && peak < 1.008f)
            assertEquals(1f, card.scaleX, 0f)
            assertEquals(0, actions)
        }
    }

    @Test fun sameFrameTapShowsCompressionThenReboundAndTheNextTouchOwnsTheOnlyPose() {
        setup(390)
        val statusCard = child(R.id.status_card)
        val speed = child(R.id.speed_card)
        val next = (speed.parent.parent as View).top
        surfaceTouch(speed, MotionEvent.ACTION_DOWN)
        surfaceTouch(speed, MotionEvent.ACTION_UP)
        assertTrue(speed.scaleX < 1f)
        var smallest = 1f
        var largest = 1f
        repeat(26) {
            idle(16)
            smallest = minOf(smallest, speed.scaleX)
            largest = maxOf(largest, speed.scaleX)
            assertEquals(next, (speed.parent.parent as View).top)
        }
        assertTrue(smallest < 0.976f && largest > 1.002f)
        assertEquals(1f, speed.scaleX, 0f)
        surfaceTouch(speed, MotionEvent.ACTION_DOWN)
        surfaceTouch(speed, MotionEvent.ACTION_UP)
        idle(48)
        surfaceTouch(statusCard, MotionEvent.ACTION_DOWN)
        assertEquals(1f, speed.scaleX, 0f)
        assertTrue(statusCard.scaleX < 1f)
        surfaceTouch(statusCard, MotionEvent.ACTION_CANCEL)
        assertEquals(1f, statusCard.scaleX, 0f)
        assertEquals(0, power)
    }

    @Test fun aTouchStoppingInertiaAndASecondContactDoNotLeaveStaleTransforms() {
        saved = DashboardLayout(cards = DashboardWidget.entries.toList()).encode()
        setup(390)
        val card = child(R.id.speed_card)
        assertTrue(list.fling(0, 1200))
        assertEquals(RecyclerView.SCROLL_STATE_SETTLING, list.scrollState)
        surfaceTouch(card, MotionEvent.ACTION_DOWN)
        repeat(6) { idle(16) }
        assertTrue(card.scaleX < 0.98f)
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        assertEquals(1f, card.scaleX, 0f)
        list.stopScroll()
        val segment = child(R.id.segment_global)
        val group = child(R.id.outbound_modes) as DashboardModeGroup
        surfaceTouch(segment, MotionEvent.ACTION_DOWN, title = false)
        surfaceTouch(segment, MotionEvent.ACTION_UP, title = false)
        assertTrue(group.ticking)
        surfaceTouch(card, MotionEvent.ACTION_DOWN)
        idle(16)
        assertFalse(group.ticking)
        assertTrue(card.scaleX < 1f)
        surfaceTouch(card, MotionEvent.ACTION_CANCEL)
        assertEquals(1f, card.scaleX, 0f)
    }

    @Test fun passiveSurfacesRespectDisabledSystemAnimations() {
        setup(320, 2f)
        val resolver = activity.contentResolver
        val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = android.provider.Settings.Global.getFloat(resolver, key, 1f)
        val card = child(R.id.status_card)
        try {
            android.provider.Settings.Global.putFloat(resolver, key, 0f)
            surfaceTouch(card, MotionEvent.ACTION_DOWN)
            repeat(10) { idle(16) }
            assertEquals(1f, card.scaleX, 0f)
            surfaceTouch(card, MotionEvent.ACTION_UP)
            assertFalse(card.isClickable)
        } finally {
            android.provider.Settings.Global.putFloat(resolver, key, previous)
        }
    }

    @Test fun pressReboundsAndKeepsTheOriginalLayout() {
        setup(390)
        val card = child(R.id.profile_card)
        val small = child(R.id.widget_edit)
        for (view in listOf(card, small)) {
            val bounds = listOf(view.left, view.top, view.right, view.bottom)
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    view.width / 2f, view.height / 2f, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            repeat(15) { idle(16) }
            assertEquals(if (view == card) 0.975f else 0.95f, view.scaleX, 0.005f)
            assertEquals(view.scaleX, view.scaleY, 0.001f)
            touch(MotionEvent.ACTION_CANCEL)
            idle(32)
            view.isPressed = true
            idle(32)
            view.isPressed = false
            repeat(18) { idle(16) }
            assertEquals(1f, view.scaleX, 0.001f)
            assertEquals(1f, view.scaleY, 0.001f)
            assertEquals(bounds, listOf(view.left, view.top, view.right, view.bottom))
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

    @Test fun ambientMotionPausesWhenSheetOccludesOrBatterySaverIsActive() {
        setup(390, dark = true)
        val board = list as DashboardList
        val button = child(R.id.power_button) as StatusPowerButton
        assertTrue(button.rotating)
        assertTrue(button.motionScale > 0f)

        // Sheet occlusion stops ambient motion immediately and resumes on dismissal.
        board.occluded = true
        assertFalse(button.rotating)
        assertEquals(0f, button.motionScale, 0f)
        board.occluded = false
        assertTrue(button.rotating)
        assertTrue(button.motionScale > 0f)

        // Battery Saver stops ambient motion upon broadcast and resumes once disabled.
        val powerManager = screen.context.getSystemService(android.os.PowerManager::class.java)
        val shadowPower = shadowOf(powerManager)
        try {
            shadowPower.setIsPowerSaveMode(true)
            screen.context.sendBroadcast(android.content.Intent(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            idle(32)
            assertFalse(button.rotating)
            assertEquals(0f, button.motionScale, 0f)
        } finally {
            shadowPower.setIsPowerSaveMode(false)
            screen.context.sendBroadcast(android.content.Intent(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            idle(32)
        }
        assertTrue(button.rotating)
        assertTrue(button.motionScale > 0f)
    }

    @Test fun rtlValuesAlignUnderHeadersAndDumpOptionalScreenshots() {
        val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
        fun dump(name: String, w: Int, scale: Float, rtl: Boolean, dark: Boolean): Bitmap {
            setup(w, scale = scale, rtl = rtl, dark = dark)
            val bmp = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(bmp))
            if (dir != null) {
                java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
            return bmp
        }

        val rtlBmp = dump("dashboard_rtl_fixed.png", 720, 1f, rtl = true, dark = false)
        try {
            val org = child(R.id.exit_probe_org) as android.widget.TextView
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, org.textAlignment)
            assertNotNull(org.layout)
            assertTrue(
                "expected LTR value aligned to RTL start edge: right=${org.layout.getLineRight(0)} width=${org.width}",
                org.layout.getLineRight(0) >= org.width - 8f
            )
            // Verify actual rendered text pixels appear near the right edge of exit_probe_org.
            val loc = IntArray(2)
            org.getLocationInWindow(loc)
            val bg = screen.context.resolveThemedColor(R.attr.dashCard)
            var maxInkX = -1
            for (y in loc[1] until (loc[1] + org.height).coerceAtMost(rtlBmp.height)) {
                for (x in loc[0] until (loc[0] + org.width).coerceAtMost(rtlBmp.width)) {
                    if (rtlBmp.getPixel(x, y) != bg) maxInkX = maxOf(maxInkX, x - loc[0])
                }
            }
            assertTrue("expected RTL ink near right edge: maxInkX=$maxInkX width=${org.width}", maxInkX >= org.width * 3 / 4)
        } finally {
            rtlBmp.recycle()
        }

        if (dir != null) {
            dump("dashboard_dark_fixed.png", 390, 1f, rtl = false, dark = true).recycle()
            dump("dashboard_large_fixed.png", 320, 2f, rtl = false, dark = false).recycle()
            if (android.os.Build.VERSION.SDK_INT == 35) {
                setup(390, scale = 1f, rtl = true, dark = true)
                child(R.id.widget_edit).performClick()
                idle(32)
                // Remove one removable card so both the drag/addable hint and an add row are visible.
                val firstHolder = list.findViewHolderForAdapterPosition(1)
                val box = (firstHolder?.itemView as? ViewGroup)?.getChildAt(0) as? ViewGroup
                val removeButton = box?.let { b ->
                    (0 until b.childCount).map { b.getChildAt(it) }
                        .filterIsInstance<android.widget.ImageButton>().firstOrNull()
                }
                removeButton?.performClick()
                idle(32)
                val adapter = checkNotNull(list.adapter)
                list.scrollToPosition(adapter.itemCount - 1)
                idle(32)
                val hintPos = (0 until list.childCount)
                    .map { list.getChildAt(it) }
                    .flatMap { row ->
                        val frame = (row as? ViewGroup)?.getChildAt(0) as? ViewGroup
                        if (frame != null) (0 until frame.childCount).map { frame.getChildAt(it) } else emptyList()
                    }
                    .filterIsInstance<android.widget.TextView>()
                    .firstOrNull { it.text.contains(screen.context.getString(R.string.widget_drag)) }
                assertNotNull("expected edit-mode drag hint", hintPos)
                assertEquals(View.TEXT_ALIGNMENT_VIEW_START, hintPos!!.textAlignment)
                child(R.id.dash_header).applyDashHeaderScrim()
                val editBmp = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
                val editCanvas = Canvas(editBmp)
                editCanvas.drawColor(screen.context.resolveThemedColor(R.attr.dashBackground))
                screen.draw(editCanvas)
                java.io.FileOutputStream(java.io.File(dir, "dashboard_edit_dark_rtl.png")).use { out ->
                    editBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                editBmp.recycle()
            }
        }
    }
}

package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ShellDesign
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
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
@Config(sdk = [29, 31, 35], qualifiers = "mdpi")
class DashboardControlsTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @org.junit.After fun tearDown() { controller.pause().stop().destroy() }

    private fun themed(dark: Boolean, scale: Float): Context {
        val config = Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        }
        val base = activity.createConfigurationContext(config)
        return ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
    }

    private fun View.place(w: Int, height: Int? = null) {
        repeat(3) {
            measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height ?: 900,
                    if (height == null) View.MeasureSpec.AT_MOST else View.MeasureSpec.EXACTLY))
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private fun View.child(id: Int) = checkNotNull(findViewById<View>(id))

    @Test fun exitActionsShareOneCenterAcrossResults() {
        for (dark in listOf(false, true)) for ((width, scale) in listOf(
            320 to 2f, 360 to 1f, 412 to 1.3f, 720 to 1f
        )) {
            val ctx = themed(dark, scale)
            val card = LayoutInflater.from(ctx).inflate(R.layout.dashboard_status, null) as ViewGroup
            val refresh = card.child(R.id.exit_probe_refresh)
            val info = card.child(R.id.exit_probe_info)
            val row = card.child(R.id.exit_probe_row)
            var taps = 0
            var details = 0
            val status = DashboardStatus(card, {}, { taps++ }, { details++ })
            fun rect(view: View) = Rect().also {
                view.getDrawingRect(it)
                card.offsetDescendantRectToMyCoords(view, it)
            }
            fun verify(checking: Boolean = false) {
                card.place(width - 32)
                val icon = rect(refresh)
                val button = rect(info)
                assertTrue(abs(icon.centerY() - button.centerY()) <= 1)
                assertFalse(Rect.intersects(icon, button))
                assertTrue(rect(row).contains(icon))
                assertTrue(icon.height() >= 48 && icon.width() >= 48)
                assertTrue(button.height() >= 48 && button.width() >= 48)
                assertTrue(row.isFocusable && row.isClickable && info.isClickable)
                assertFalse(row.contentDescription.isNullOrBlank())
                assertFalse(info.contentDescription.isNullOrBlank())
                val before = taps
                row.performClick()
                assertEquals(before + if (checking) 0 else 1, taps)
                val previous = details
                info.performClick()
                assertEquals(previous + 1, details)
            }
            for (running in listOf(false, true)) {
                status.setRunning(running)
                status.setExit(ctx.getString(if (running) R.string.exit_probe_title
                    else R.string.exit_probe_system), false, null, null, null, null)
                verify()
                status.setExit(ctx.getString(R.string.exit_probe_checking), true, null, null, null, null)
                verify(checking = true)
                status.setExit("🇨🇦 2001:0db8:aaaa:bbbb:cccc:dddd:eeee:1234", false,
                    ctx.getString(R.string.exit_probe_residential), ctx.getString(R.string.exit_probe_quality_good),
                    "Example Network ".repeat(10), 95)
                verify()
                status.setExit("192.0.2.2", false, ctx.getString(R.string.exit_probe_unknown),
                    ctx.getString(R.string.exit_probe_quality_unknown), null, null)
                verify()
                status.setExit(ctx.getString(R.string.exit_probe_failed), false, null, null, null, null)
                verify()
            }
        }
    }

    @Test fun flagsAreRoundFlatAssetsAndNotEmoji() {
        val ctx = themed(true, 1f)
        assertNull(CountryFlag.read(ctx, "ZZ"))
        for (code in listOf("JP", "SG", "BR", "US", "DE", "CA", "TW", "ZA")) {
            val tile = checkNotNull(CountryFlag.read(ctx, code)) { code }
            assertEquals(144, tile.width)
            assertEquals(144, tile.height)
            val flag = ExitFlag(ctx, null)
            flag.setCountry(code, false)
            flag.place(120, 120)
            val bitmap = android.graphics.Bitmap.createBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888)
            flag.draw(android.graphics.Canvas(bitmap))
            for (i in 0 until 360 step 5) {
                val angle = Math.toRadians(i.toDouble())
                fun pixel(radius: Int) = bitmap.getPixel((60 + radius * kotlin.math.cos(angle)).toInt(),
                    (60 + radius * kotlin.math.sin(angle)).toInt())
                assertEquals("$code $i", 255, android.graphics.Color.alpha(pixel(49)))
                assertEquals("$code $i", 0, android.graphics.Color.alpha(pixel(54)))
                if (code == "JP") {
                    assertEquals(0xffeeeeee.toInt(), pixel(49))
                    assertEquals(0xffd80027.toInt(), pixel(12))
                }
            }
            bitmap.recycle()
        }
    }

    @Test fun stablePowerAndExit() {
        for (dark in listOf(false, true)) for ((width, scale) in listOf(
            320 to 1f, 360 to 1f, 320 to 2f, 412 to 1.3f, 720 to 1f
        )) {
            val ctx = themed(dark, scale)
            val card = LayoutInflater.from(ctx).inflate(R.layout.dashboard_status, null)
            val power = card.child(R.id.power_button)
            val row = card.child(R.id.exit_probe_row)
            val info = card.child(R.id.exit_probe_info)
            var taps = 0
            var refreshes = 0
            var details = 0
            val status = DashboardStatus(card, { taps++ }, { refreshes++ }, { details++ })
            status.setRunning(false)
            status.setExit(ctx.getString(R.string.exit_probe_system), false, null, null, null, null)
            card.place(width - 32)
            assertTrue(power.width in 84..100)
            assertEquals(power.width, power.height)
            assertTrue(power.isEnabled && power.isFocusable)
            assertEquals(ctx.getString(R.string.tap_to_start), power.contentDescription)
            assertTrue(row.height >= 48 && info.width >= 48)
            val idleHeight = card.height
            checkNotNull(CountryFlag.read(ctx, "JP"))
            status.setExit("255.255.255.255", false, "Test", "Good", "Example", 92, "JP")
            card.place(width - 32)
            val ip = card.child(R.id.exit_probe_title) as TextView
            assertEquals("clipped IP $width $scale", 0, ip.layout.getEllipsisCount(0))
            assertEquals(idleHeight, card.height)
            repeat(2) { power.performClick() }
            assertEquals(1, taps)
            assertFalse(power.isEnabled)
            assertEquals(true, status.pendingTarget)
            assertEquals(ctx.getString(R.string.dash_starting), power.contentDescription)
            status.setRunning(false, finished = true) // permission denied
            assertTrue(power.isEnabled)
            assertNull(status.pendingTarget)
            power.performClick()
            status.setRunning(true)
            assertTrue(power.isEnabled)
            assertEquals(ctx.getString(R.string.dash_tap_to_stop), power.contentDescription)
            status.setDuration(SystemClock.elapsedRealtime() - 3661000L)
            status.setExit("🇨🇦 2001:0db8:aaaa:bbbb:cccc:dddd:eeee:1234", false,
                ctx.getString(R.string.exit_probe_residential),
                ctx.getString(R.string.exit_probe_quality_unknown), "Example Network ".repeat(10), null)
            card.place(width - 32)
            assertTrue(card.child(R.id.running_duration).visibility == View.VISIBLE)
            assertTrue(card.child(R.id.exit_probe_org).width > 24)
            val title = card.child(R.id.exit_probe_title) as TextView
            assertEquals(1, title.lineCount)
            for (id in listOf(R.id.exit_probe_quality, R.id.exit_probe_type, R.id.service_status)) {
                val field = card.child(id) as TextView
                assertTrue(field.width > 0 && field.height > 0)
                assertTrue(field.layout.getEllipsisCount(0) == 0)
                assertTrue(field.right <= (field.parent as View).width)
            }
            assertEquals(idleHeight, card.height)
            if (dark && width == 360 && scale == 1f && Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { dir ->
                val outDir = java.io.File(dir).apply { mkdirs() }
                val bmp = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                val tv = android.util.TypedValue()
                ctx.theme.resolveAttribute(R.attr.dashBackground, tv, true)
                canvas.drawColor(tv.data)
                card.draw(canvas)
                java.io.File(outDir, "status_card_running_dark.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            row.performClick()
            info.performClick()
            status.setExit("Checking", true, null, null, null, null)
            row.performClick()
            assertEquals(1, refreshes)
            assertEquals(1, details)
            repeat(2) { power.performClick() }
            assertEquals(3, taps)
            assertFalse(power.isEnabled)
            assertEquals(ctx.getString(R.string.dash_stopping), power.contentDescription)
            status.setRunning(false)
            status.setDuration(null)
            assertTrue(power.isEnabled)
            assertEquals("—", (card.child(R.id.running_duration) as TextView).text.toString())
            card.place(width - 32)
            assertEquals(idleHeight, card.height)
        }
    }

    @Test fun oneSlidingIndicatorWithDragOnlyTicks() {
        // The production application declares supportsRtl. Standalone library
        // test manifests may omit the flag and silently resolve RTL as LTR.
        val appInfo = activity.applicationInfo
        appInfo.flags = appInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for (rtl in listOf(false, true)) for (scale in listOf(1f, 1.8f)) {
            val ctx = themed(rtl, scale)
            val shell = LayoutInflater.from(ctx).inflate(R.layout.design_shell, null)
            val nav = shell.child(R.id.bottom_nav)
            (nav.parent as? ViewGroup)?.removeView(nav)
            val height = ShellDesign.navHeight(ctx)
            val width = 320 - 2 * ctx.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_side)
            val host = FrameLayout(ctx)
            host.addView(nav, FrameLayout.LayoutParams(width, height))
            activity.setContentView(host)
            val row = nav.child(R.id.nav_row)
            row.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val marker = nav.child(R.id.nav_indicator)
            val items = listOf(R.id.nav_dashboard, R.id.nav_proxy, R.id.nav_profiles, R.id.nav_tools).map { nav.child(it) }
            val icons = listOf(R.id.nav_dashboard_icon, R.id.nav_proxy_icon, R.id.nav_profiles_icon, R.id.nav_tools_icon)
            val texts = listOf(R.id.nav_dashboard_text, R.id.nav_proxy_text, R.id.nav_profiles_text, R.id.nav_tools_text)
            val ticks = mutableListOf<Int>()
            val changes = mutableListOf<Int>()
            lateinit var slider: NavSlider
            fun select(i: Int) {
                changes.add(i)
                slider.selected(i)
            }
            slider = NavSlider(row, marker, items, ticks::add, ::select)
            items.forEachIndexed { i, v ->
                assertTrue(v.isClickable && v.isFocusable)
                assertNull(v.background)
                if (Build.VERSION.SDK_INT >= 23) assertNull(v.foreground)
                v.setOnClickListener { select(i) }
                slider.bind(i, nav.child(icons[i]), nav.child(texts[i]) as TextView)
            }
            slider.selected(0)
            shadowOf(Looper.getMainLooper()).idleFor(100L, TimeUnit.MILLISECONDS)
            nav.place(width, height)
            fun send(index: Int, action: Int, dx: Float = 0f, dy: Float = 0f) {
                val v = items[index]
                val event = MotionEvent.obtain(0L, SystemClock.uptimeMillis(), action,
                    v.width / 2f + dx, v.height / 2f + dy, 0)
                try {
                    assertTrue(v.dispatchTouchEvent(event))
                    assertEquals(View.VISIBLE, marker.visibility)
                    assertEquals(1f, marker.alpha, 0f)
                    assertTrue(marker.width > 0)
                } finally {
                    event.recycle()
                }
            }
            fun tap(i: Int) {
                send(i, MotionEvent.ACTION_DOWN)
                assertTrue(nav.child(icons[i]).scaleX < 1f)
                send(i, MotionEvent.ACTION_UP)
            }
            fun settle(i: Int) {
                shadowOf(Looper.getMainLooper()).idleFor(320L, TimeUnit.MILLISECONDS)
                assertEquals(items[i].left.toFloat(), marker.translationX, 1f)
            }
            tap(2)
            tap(1)
            tap(0)
            tap(0)
            settle(0)
            assertEquals(0, ticks.size)
            changes.clear()
            val pitch = (items[1].left - items[0].left).toFloat()
            assertEquals(rtl, pitch < 0)
            send(0, MotionEvent.ACTION_DOWN)
            send(0, MotionEvent.ACTION_MOVE, pitch * 0.38f)
            assertTrue(abs(marker.translationX - items[0].left - pitch * 0.38f) < 2)
            assertEquals(0, ticks.size)
            row.requestLayout()
            nav.place(width, height)
            for (step in listOf(0.62f, 0.9f, 1f, 1.2f, 1.7f, 2.9f, 8f, 8f)) {
                send(0, MotionEvent.ACTION_MOVE, pitch * step)
                assertTrue(marker.translationX >= 0 && marker.translationX + marker.width <= row.width)
            }
            assertEquals(3, ticks.size)
            val tick = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
                else HapticFeedbackConstants.CLOCK_TICK
            assertTrue(ticks.all { it == tick })
            assertTrue(changes.isEmpty())
            send(0, MotionEvent.ACTION_UP, pitch * 8)
            settle(3)
            assertEquals(listOf(3), changes)
            send(3, MotionEvent.ACTION_DOWN)
            send(3, MotionEvent.ACTION_MOVE, -pitch * 0.8f)
            send(3, MotionEvent.ACTION_CANCEL)
            settle(3)
            assertEquals(4, ticks.size)
            assertEquals(listOf(3), changes)
            send(3, MotionEvent.ACTION_DOWN)
            send(3, MotionEvent.ACTION_MOVE, 1f, 70f)
            send(3, MotionEvent.ACTION_UP, 1f, 70f)
            assertEquals(listOf(3), changes)
            slider.cancel() // ViewPager2 drag begins
            slider.selected(2) // page selected by swipe
            settle(2)
            assertEquals(4, ticks.size)

            // Begin on an unselected tab. Only candidate changes tick, never the
            // initial pickup, repeated moves over one candidate or the release.
            changes.clear()
            ticks.clear()
            send(1, MotionEvent.ACTION_DOWN)
            send(1, MotionEvent.ACTION_MOVE, pitch * 0.37f)
            assertTrue(ticks.isEmpty())
            send(1, MotionEvent.ACTION_MOVE, pitch * 0.84f)
            send(1, MotionEvent.ACTION_MOVE, pitch * 1.06f)
            send(1, MotionEvent.ACTION_MOVE, pitch * 1.82f)
            assertEquals(listOf(tick, tick), ticks)
            assertTrue(changes.isEmpty())
            send(1, MotionEvent.ACTION_UP, pitch * 1.94f)
            settle(3)
            assertEquals(listOf(3), changes)
            assertEquals(listOf(tick, tick), ticks)
        }
    }
}

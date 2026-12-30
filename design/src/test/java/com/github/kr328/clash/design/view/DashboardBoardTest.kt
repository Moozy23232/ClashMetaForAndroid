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
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private lateinit var screen: View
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
        val status = DashboardStatus(child(R.id.status_card), { power++ }, {}, {})
        status.setRunning(true)
        status.setProfile("Example")
        status.setDuration(0L)
        status.setExit("🇨🇦 2001:db8::1", false, "Mobile", "Good", "Example Network", 90)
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
}

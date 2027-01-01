package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import java.util.Locale
import java.util.UUID
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class DashboardDetailTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @org.junit.After fun tearDown() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        controller.pause().stop().destroy()
    }

    private fun configure(scale: Float, dark: Boolean, rtl: Boolean): LinearLayout {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        val ctx = ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        val root = LayoutInflater.from(ctx).inflate(R.layout.design_main, null)
        val screen = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(ctx.resolveThemedColor(R.attr.dashBackground))
            setPadding(16, 8, 16, 8)
        }
        for (id in listOf(R.id.speed_card, R.id.mode_card, R.id.profile_card)) {
            val card = root.findViewById<View>(id)!!
            (card.parent as ViewGroup).removeView(card)
            screen.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
        for (i in 0 until (screen.getChildAt(2) as ViewGroup).childCount) {
            ((screen.getChildAt(2) as ViewGroup).getChildAt(i) as? UsageBarView)?.usageProgress = 84
        }
        return screen
    }

    private fun View.place(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun verify(text: TextView) {
        val layout = checkNotNull(text.layout)
        assertTrue(text.width > 0 && text.height > 0)
        for (i in 0 until layout.lineCount) {
            assertEquals("truncated ${text.text}", 0, layout.getEllipsisCount(i))
            assertTrue("clipped ${text.text} in ${text.width}, line ${layout.getLineWidth(i)}",
                layout.getLineWidth(i) <= text.width + 1)
        }
    }

    @Test fun modePressNeverCoversIconsOrLabelsEvenWhenRejected() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        for (dark in listOf(true, false)) {
            val screen = configure(1f, dark, false)
            activity.setContentView(screen)
            screen.place(390)
            val buttons = listOf(R.id.segment_rule, R.id.segment_global, R.id.segment_direct)
                .map { screen.findViewById<LinearLayout>(it)!! }
            val group = screen.findViewById<DashboardModeGroup>(R.id.outbound_modes)!!
            fun select(index: Int) = group.showMode(buttons[index].id)
            fun frame(selected: Int) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(16, java.util.concurrent.TimeUnit.MILLISECONDS)
                assertEquals(listOf(buttons[selected]), buttons.filter { it.isSelected })
                for (button in buttons) {
                    assertNull(button.foreground)
                    assertEquals(1f, button.alpha)
                    val bitmap = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
                    button.draw(Canvas(bitmap))
                    for (i in 0..1) {
                        val child = button.getChildAt(i)
                        val target = android.graphics.Color.valueOf((button.getChildAt(1) as TextView).currentTextColor)
                        var solid = 0
                        for (y in child.top until child.bottom) for (x in child.left until child.right) {
                            val color = android.graphics.Color.valueOf(bitmap.getPixel(x, y))
                            val distance = kotlin.math.abs(color.red() - target.red()) +
                                kotlin.math.abs(color.green() - target.green()) +
                                kotlin.math.abs(color.blue() - target.blue())
                            if (distance < 0.42f && color.alpha() >= 0.95f) solid++
                        }
                        assertTrue("Empty mode child $i dark=$dark selected=$selected", solid > 4)
                    }
                    bitmap.recycle()
                }
            }
            select(0)
            for (success in listOf(false, true)) {
                var actual = 0
                for (index in listOf(1, 2, 0)) {
                    val button = buttons[index]
                    button.setOnClickListener { if (success) { actual = index; select(index) } }
                    val down = android.os.SystemClock.uptimeMillis()
                    fun touch(action: Int) {
                        val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(),
                            action, button.left + button.width / 2f, button.height / 2f, 0)
                        group.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    touch(android.view.MotionEvent.ACTION_DOWN)
                    repeat(10) { frame(actual) }
                    touch(android.view.MotionEvent.ACTION_UP)
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    repeat(4) { frame(if (success) index else 0) }
                }
            }
        }
    }

    @Test fun changingSamplesNeverMoveTheCardsOrCoverALabel() {
        for ((w, scale) in listOf(320 to 1f, 320 to 2f, 360 to 1f, 412 to 1.3f, 592 to 1f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                val screen = configure(scale, dark, rtl)
                val speed = screen.findViewById<DashboardSpeedCard>(R.id.speed_card)!!
                val pair = screen.findViewById<LinearLayout>(R.id.speed_tiles)!!
                val summary = screen.findViewById<TextView>(R.id.speed_summary)!!
                val fields = mutableListOf<TextView>()
                for (i in 0..1) {
                    val tile = pair.getChildAt(i) as DashboardSpeedTile
                    val chart = tile.getChildAt(0) as TrafficHistoryView
                    chart.setSeriesColor(screen.context.resolveThemedColor(R.attr.dashAccent), i == 0)
                    val samples = intArrayOf(2, 4, 7, 6, 4, 2, 1, 1, 2, 2, 4, 7, 11, 12, 10,
                        9, 6, 5, 5, 3, 4, 5, 5, 4, 3, 4, 6, 9, 14, 16)
                    repeat(30) { chart.append(samples[(it + i * 6) % samples.size] * 1024L) }
                    val content = tile.getChildAt(1) as LinearLayout
                    val figure = content.getChildAt(1) as LinearLayout
                    fields += figure.getChildAt(0) as TextView
                    fields += figure.getChildAt(1) as TextView
                    fields += content.getChildAt(2) as TextView
                }
                fun apply(value: String, unit: String) {
                    summary.text = screen.context.getString(R.string.format_traffic_forwarded, "$value $unit")
                    fields.chunked(3).forEach { (number, suffix, total) ->
                        number.text = value
                        suffix.text = "$unit/s"
                        total.text = screen.context.getString(R.string.dash_format_cumulative, "$value $unit")
                    }
                    screen.place(w)
                    fields.forEach(::verify)
                    if (summary.visibility == View.VISIBLE) verify(summary)
                }
                apply("0", "B")
                val height = speed.height
                val columns = pair.orientation
                if (scale == 1f && w >= 360) assertEquals(LinearLayout.HORIZONTAL, columns)
                if (scale == 2f) assertEquals(LinearLayout.VERTICAL, columns)
                for (value in listOf("1024", "99.9", "8.88")) {
                    apply(value, "MiB")
                    assertEquals(height, speed.height)
                    assertEquals(columns, pair.orientation)
                }
                val left = pair.getChildAt(0)
                val right = pair.getChildAt(1)
                if (columns == LinearLayout.VERTICAL) {
                    assertEquals(0, left.left)
                    assertEquals(0, right.left)
                    assertEquals(pair.width, right.right)
                    assertEquals(pair.width, left.right)
                    assertEquals(10, right.top - left.bottom)
                } else {
                    assertEquals(10, maxOf(left.left, right.left) - minOf(left.right, right.right))
                    assertEquals(0, minOf(left.left, right.left))
                    assertEquals(pair.width, maxOf(left.right, right.right))
                }
                for (i in 0..1) {
                    val tile = pair.getChildAt(i) as DashboardSpeedTile
                    val chart = tile.getChildAt(0)
                    val bitmap = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888)
                    tile.draw(Canvas(bitmap))
                    assertEquals(0, bitmap.getPixel(tile.width - 1, tile.height - 1))
                    assertEquals(0, bitmap.getPixel(0, tile.height - 1))
                    bitmap.recycle()
                    val content = tile.getChildAt(1) as LinearLayout
                    assertTrue(chart.top >= content.getChildAt(0).bottom)
                    assertEquals(tile.height, chart.bottom)
                    assertTrue(chart.height > 0)
                    assertTrue(tile.height >= (tile.width / 1.45).toInt())
                }
                val buttons = listOf(R.id.segment_rule, R.id.segment_global, R.id.segment_direct)
                    .map { screen.findViewById<LinearLayout>(it)!! }
                for (button in buttons) {
                    assertTrue(button.isClickable && button.isFocusable)
                    assertTrue(button.height >= 52)
                    assertEquals(buttons.first().height, button.height)
                    verify(button.getChildAt(1) as TextView)
                }
                val frame = Bitmap.createBitmap(w, screen.height, Bitmap.Config.ARGB_8888)
                screen.draw(Canvas(frame))
                frame.recycle()
            }
        }
    }

    @Test fun switcherPreservesIdentityAndNeverResubmitsTheCurrentProfile() {
        val choices = listOf(
            DashboardProfileChoice(UUID.randomUUID(), "Example", "URL", true),
            DashboardProfileChoice(UUID.randomUUID(), "Example", "URL", false),
            DashboardProfileChoice(UUID.randomUUID(), "Very long title ".repeat(12), "File", false),
        )
        for (rtl in listOf(false, true)) {
            val screen = configure(2f, rtl, rtl)
            val calls = mutableListOf<UUID>()
            val sheet = ProfileSwitcherSheet(screen.context, choices, {}, calls::add)
            sheet.layoutDirection = screen.layoutDirection
            sheet.place(320)
            if (android.os.Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { dir ->
                val outDir = java.io.File(dir).apply { mkdirs() }
                val bmp = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(screen.context.resolveThemedColor(R.attr.dashCard))
                sheet.draw(canvas)
                val name = if (rtl) "profile_switcher_dark_rtl.png" else "profile_switcher_light_ltr.png"
                java.io.File(outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            val list = sheet.getChildAt(sheet.childCount - 1) as RecyclerView
            val active = list.findViewHolderForAdapterPosition(0)!!.itemView as ViewGroup
            val textColumn = active.getChildAt(0) as ViewGroup
            val activeTitle = textColumn.getChildAt(0) as TextView
            val activeType = textColumn.getChildAt(1) as TextView
            val check = active.getChildAt(1)
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, activeTitle.textAlignment)
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, activeType.textAlignment)
            if (rtl) {
                assertTrue("checkmark should stay left of text column in RTL", check.right <= textColumn.left)
                assertTrue("title should right-align in RTL", activeTitle.layout.getLineRight(0) >= activeTitle.width - 2)
            } else {
                assertTrue("checkmark should stay right of text column in LTR", check.left >= textColumn.right)
            }
            assertTrue(active.isSelected)
            assertFalse(active.isClickable)
            assertTrue(calls.isEmpty())
            val next = list.findViewHolderForAdapterPosition(1)!!.itemView
            assertTrue(next.isFocusable && next.isClickable && next.height >= 48)
            next.performClick()
            next.performClick()
            assertEquals(listOf(choices[1].id), calls)
        }
    }

    @Test fun curvesCannotInventExtremaBetweenSamples() {
        for (left in listOf(-90f, -1f, 0f, 1f, 90f)) for (right in listOf(-90f, -1f, 0f, 1f, 90f)) {
            val value = trafficTangent(left, right)
            if (left * right <= 0f) assertEquals(0f, value, 0f)
            else {
                assertTrue(value * left > 0)
                assertTrue(kotlin.math.abs(value) <= 2 * minOf(kotlin.math.abs(left), kotlin.math.abs(right)))
            }
        }
    }

    @Test fun subscriptionMetadataCanExpandAndCollapseWithoutLosingEitherField() {
        for (rtl in listOf(false, true)) {
            val screen = configure(2f, false, rtl)
            val profile = screen.findViewById<LinearLayout>(R.id.profile_card)!!
            val rows = (0 until profile.childCount).map(profile::getChildAt).filterIsInstance<DashboardFields>()
            assertEquals(2, rows.size)
            for (row in rows) {
                row.visibility = View.VISIBLE
                val first = row.getChildAt(0) as TextView
                val second = row.getChildAt(1) as TextView
                first.text = "100% used"
                second.text = "1024 MiB / 1024 GiB"
                screen.place(320)
                assertEquals(LinearLayout.VERTICAL, row.orientation)
                assertTrue(second.top >= first.bottom)
                verify(first)
                verify(second)
                first.text = "1%"
                second.text = "1 B"
                screen.place(592)
                assertEquals(LinearLayout.HORIZONTAL, row.orientation)
                verify(first)
                verify(second)
                second.visibility = View.GONE
                screen.place(320)
                assertEquals(row.width, first.width)
            }
        }
    }
}

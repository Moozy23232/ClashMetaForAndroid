package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ShellDesign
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
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h900dp-mdpi")
class ShellPageSlideTest {
    private val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
    private val tabs = intArrayOf(R.id.nav_dashboard, R.id.nav_proxy, R.id.nav_profiles, R.id.nav_tools)
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        controller.pause().stop().destroy()
    }


    private fun frames(count: Int) {
        repeat(count) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }
    }

    private fun shell(width: Int, rtl: Boolean, scale: Float = if (rtl) 2f else 1f): ShellDesign {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
        })
        val context = ContextThemeWrapper(base, if (rtl) R.style.AppThemeDark else R.style.AppThemeLight)
        val shell = ShellDesign(context)
        shell.root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        colors.forEachIndexed { index, color ->
            shell.setPageView(index, View(context).apply { setBackgroundColor(color) })
        }
        activity.setContentView(FrameLayout(activity).apply { addView(shell.root, width, 690) })
        frames(8)
        assertEquals(width, shell.root.width)
        while (shell.tabChanges.tryReceive().isSuccess) Unit
        return shell
    }

    @Test fun compactBarSharesOneMeasuredFrameWithItsGlassAndPageClearance() {
        for ((width, rtl, scale) in listOf(Triple(320, true, 2f), Triple(390, false, 1f),
            Triple(390, true, 1f), Triple(720, false, 1.5f))) {
            val shell = shell(width, rtl, scale)
            fun view(id: Int) = checkNotNull(shell.root.findViewById<View>(id))
            val overlay = view(R.id.bottom_nav_overlay)
            val bar = view(R.id.bottom_nav)
            val marker = view(R.id.nav_indicator)
            val tint = view(R.id.nav_tint)
            val blur = view(R.id.nav_blur)
            val row = view(R.id.nav_row)
            assertEquals(20, bar.left)
            assertEquals(width - 20, bar.right)
            assertEquals(66 + (16 * (scale - 1f)).toInt(), bar.height)
            assertEquals(bar.height + 16, overlay.height)
            assertEquals(overlay.height, ShellDesign.bottomOverlayHeight(bar.context))
            assertEquals(690, overlay.bottom)
            val layers = if (android.os.Build.VERSION.SDK_INT >= 31) {
                assertTrue(blur.isShown)
                listOf(tint, blur, row)
            } else {
                assertEquals(View.GONE, blur.visibility)
                listOf(tint, row)
            }
            for (layer in layers) {
                assertEquals(bar.width, layer.width)
                assertEquals(bar.height, layer.height)
            }
            val labels = listOf(R.id.nav_dashboard_text, R.id.nav_proxy_text,
                R.id.nav_profiles_text, R.id.nav_tools_text)
            shell.setUpdateAvailable(true)
            for (index in listOf(0, 3, 1, 2)) {
                if (index != 0) assertTrue(view(tabs[index]).performClick())
                frames(25)
                val item = view(tabs[index])
                val label = view(labels[index]) as android.widget.TextView
                assertTrue(item.width >= 48 && item.height >= 48)
                assertTrue(label.top >= 24 && label.bottom <= item.height)
                assertTrue(label.layout.height <= label.height)
                assertEquals(0, label.layout.getEllipsisCount(0))
                if (index == 0 && label.text != bar.context.getString(R.string.dashboard)) {
                    assertEquals(bar.context.getString(R.string.dashboard), label.contentDescription)
                }
                if (scale == 1f) assertEquals(11f, label.textSize, 0.01f)
                assertEquals(item.height, marker.height)
                assertEquals(item.width, marker.width)
                assertEquals(item.left.toFloat(), marker.x, 1f)
                assertEquals(6f, marker.y, 0.1f)
                assertEquals(bar.height / 2f, marker.y + marker.height / 2f, 0.5f)
                assertEquals(listOf(item), tabs.map { view(it) }.filter { it.isSelected })
                assertTrue(view(R.id.nav_update_badge).isShown)
            }
            if (android.os.Build.VERSION.SDK_INT == 35 && width == 390 && rtl) System.getProperty("cmfa.screenshotDir")?.let { dir ->
                val bmp = Bitmap.createBitmap(shell.root.width, shell.root.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(0xFF141218.toInt())
                shell.root.draw(canvas)
                java.io.File(dir, "shell_bottom_nav_dark_rtl.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            // The system navigation inset belongs below the capsule, once.
            overlay.setPadding(0, 0, 0, 37)
            frames(2)
            assertEquals(ShellDesign.bottomOverlayHeight(bar.context) + 37, overlay.height)
            assertEquals(690, overlay.bottom)
        }
    }

    @Test fun visibleDashboardResumesItsRingAndFlagAfterLeavingTheRetainedPage() {
        val shell = shell(390, false)
        val home = MainDesign(shell.root.context)
        try {
            shell.setPageView(0, home.root)
            frames(6)
            val power = checkNotNull(home.root.findViewById<StatusPowerButton>(R.id.power_button))
            val flag = checkNotNull(home.root.findViewById<ExitFlag>(R.id.exit_probe_refresh))
            power.setRunning(true)
            frames(48)
            fun checkMotion(active: Boolean) {
                assertEquals(active, flag.motionEnabled)
                assertEquals(active, power.rotating)
                val phase = power.rotationPhase
                frames(8)
                assertEquals(active, power.rotationPhase != phase)
            }
            checkMotion(true)
            for ((target, animated) in listOf(1 to true, 3 to true, 2 to false)) {
                shell.selectTab(target, animated)
                frames(24)
                checkMotion(false)
                shell.selectTab(0, animated)
                frames(24)
                checkMotion(true)
            }
            shell.selectTab(3)
            frames(23)
            shell.selectTab(0)
            shell.selectTab(1)
            frames(25)
            checkMotion(false)
            shell.selectTab(0)
            frames(24)
            checkMotion(true)
            power.setRunning(false)
            assertFalse(power.rotating)
            // Exit lookups can still run over a confirmed system route.
            assertTrue(flag.motionEnabled)
            assertFalse(flag.spinning)
        } finally {
            home.cancel()
            shell.cancel()
        }
    }

    private fun matches(pixel: Int, color: Int) =
        Color.alpha(pixel) == 255 && ((pixel xor color) and 0x00e0e0e0) == 0

    @Test fun realShellOnlyDrawsTheTwoRequestedPagesAndKeepsNavigationFixed() {
        for ((width, rtl) in listOf(320 to true, 390 to false, 720 to true)) {
            val shell = shell(width, rtl)
            val marker = checkNotNull(shell.root.findViewById<View>(R.id.nav_indicator))
            val nav = checkNotNull(shell.root.findViewById<View>(R.id.bottom_nav_overlay))
            val bottom = nav.bottom
            val image = Bitmap.createBitmap(width, 690, Bitmap.Config.ARGB_8888)
            fun scan(from: Int, to: Int): Int {
                image.eraseColor(0)
                shell.root.draw(Canvas(image))
                var count = 0
                for (x in 0 until width) {
                    val pixel = image.getPixel(x, 70)
                    if (matches(pixel, colors[to])) count++
                    else assertTrue("wrong page or gap $from to $to at $x color ${pixel.toUInt().toString(16)}",
                        matches(pixel, colors[from]))
                }
                assertTrue(marker.isShown)
                assertEquals(bottom, nav.bottom)
                assertEquals(0f, nav.translationX, 0f)
                assertEquals(0f, nav.translationY, 0f)
                return count
            }
            for (to in listOf(3, 0, 1, 2, 0)) {
                val from = shell.currentTab
                assertTrue(checkNotNull(shell.root.findViewById<View>(tabs[to])).performClick())
                val counts = List(25) { frames(1); scan(from, to) }
                assertTrue("no visible movement $counts", counts.count { it in 1 until width } >= 6)
                assertTrue(counts.zipWithNext().all { it.first <= it.second })
                assertEquals(width, counts.last())
                assertEquals(to, shell.currentTab)
                assertEquals(to, shell.tabChanges.tryReceive().getOrNull())
                assertTrue(shell.tabChanges.tryReceive().isFailure)
            }
            shell.selectTab(3)
            frames(5)
            shell.selectTab(1)
            repeat(24) { frames(1); scan(3, 1) }
            assertEquals(width, scan(3, 1))
            assertEquals(3, shell.tabChanges.tryReceive().getOrNull())
            assertEquals(1, shell.tabChanges.tryReceive().getOrNull())
            assertTrue(shell.tabChanges.tryReceive().isFailure)
            shell.selectTab(2, animate = false)
            frames(1)
            assertEquals(width, scan(1, 2))
            image.recycle()
        }
    }

    @Test fun dragFromAnyItemCommitsOnlyOnRelease() {
        for ((width, rtl) in listOf(320 to true, 390 to false)) {
            val shell = shell(width, rtl)
            fun view(id: Int) = checkNotNull(shell.root.findViewById<View>(id))
            val row = view(R.id.nav_row)
            val marker = view(R.id.nav_indicator)
            val items = tabs.map(::view)
            fun center(i: Int) = items[i].left + items[i].width / 2f
            var down = 0L
            fun send(action: Int, x: Float, y: Float = row.height / 2f) {
                val time = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) down = time
                val event = MotionEvent.obtain(down, time, action, x, y, 0)
                try {
                    assertTrue(row.dispatchTouchEvent(event))
                    assertTrue(marker.isShown)
                    assertEquals(1f, marker.alpha, 0f)
                } finally {
                    event.recycle()
                }
            }
            fun at(index: Int) {
                assertEquals(index, shell.currentTab)
                assertEquals(listOf(items[index]), items.filter { it.isSelected })
                assertEquals(row.left + center(index), marker.x + marker.width / 2, 1.1f)
                assertTrue(shell.tabChanges.tryReceive().isFailure)
            }
            for ((start, end) in listOf(1 to 3, 2 to 1, 3 to 0, 0 to 2)) {
                val original = shell.currentTab
                send(MotionEvent.ACTION_DOWN, center(start))
                val middle = center(start) * .66f + center(end) * .34f
                send(MotionEvent.ACTION_MOVE, middle)
                frames(1)
                assertEquals(row.left + middle, marker.x + marker.width / 2, 1.1f)
                send(MotionEvent.ACTION_MOVE, center(end))
                frames(2)
                assertEquals(original, shell.currentTab)
                assertTrue(shell.tabChanges.tryReceive().isFailure)
                send(MotionEvent.ACTION_UP, center(end))
                frames(24)
                assertEquals(end, shell.tabChanges.tryReceive().getOrNull())
                at(end)
            }
            send(MotionEvent.ACTION_DOWN, center(0))
            send(MotionEvent.ACTION_MOVE, center(3))
            send(MotionEvent.ACTION_CANCEL, center(3))
            frames(24)
            at(2)
            send(MotionEvent.ACTION_DOWN, center(1))
            send(MotionEvent.ACTION_MOVE, center(1) + 1, row.height + 30f)
            send(MotionEvent.ACTION_UP, center(1))
            frames(24)
            at(2)

            // The second finger lands over another item. Neither finger may generate a click.
            send(MotionEvent.ACTION_DOWN, center(1))
            send(MotionEvent.ACTION_MOVE, center(0))
            val properties = Array(2) { MotionEvent.PointerProperties().apply { id = it } }
            val coords = Array(2) { MotionEvent.PointerCoords().apply {
                x = center(it * 3)
                y = row.height / 2f
            } }
            for (action in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP)) {
                val two = MotionEvent.obtain(down, SystemClock.uptimeMillis(),
                    action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, properties, coords,
                    0, 0, 1f, 1f, 0, 0, 0, 0)
                try { row.dispatchTouchEvent(two) } finally { two.recycle() }
            }
            send(MotionEvent.ACTION_UP, center(0))
            frames(24)
            at(2)
            send(MotionEvent.ACTION_DOWN, center(0))
            send(MotionEvent.ACTION_UP, center(0))
            frames(24)
            assertEquals(0, shell.tabChanges.tryReceive().getOrNull())
            at(0)
        }
    }

    @Test fun pageSwipeAfterSliderCancellationStillSelectsOnce() {
        for (rtl in listOf(false, true)) {
            val shell = shell(390, rtl, 1f)
            val row = checkNotNull(shell.root.findViewById<View>(R.id.nav_row))
            val pager = checkNotNull(shell.root.findViewById<View>(R.id.shell_pages))
            val item = checkNotNull(row.findViewById<View>(R.id.nav_profiles))
            fun touch(view: View, action: Int, x: Float, down: Long) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(),
                    action, x, view.height / 2f, 0)
                try { view.dispatchTouchEvent(e) } finally { e.recycle() }
                frames(1)
            }
            val down = SystemClock.uptimeMillis()
            val x = item.left + item.width / 2f
            touch(row, MotionEvent.ACTION_DOWN, x, down)
            touch(row, MotionEvent.ACTION_MOVE, x - 46f, down)
            touch(row, MotionEvent.ACTION_CANCEL, x - 46f, down)
            val start = SystemClock.uptimeMillis()
            val direction = if (rtl) 1 else -1
            fun swipe(i: Int, action: Int) {
                touch(pager, action, pager.width * (.5f + direction * (i - 5) * .078f), start)
            }
            swipe(0, MotionEvent.ACTION_DOWN)
            for (i in 1..10) swipe(i, MotionEvent.ACTION_MOVE)
            swipe(10, MotionEvent.ACTION_UP)
            frames(60)
            assertEquals(1, shell.currentTab)
            assertEquals(1, shell.tabChanges.tryReceive().getOrNull())
            assertTrue(shell.tabChanges.tryReceive().isFailure)
            val marker = checkNotNull(shell.root.findViewById<View>(R.id.nav_indicator))
            val proxy = checkNotNull(row.findViewById<View>(R.id.nav_proxy))
            assertEquals((row.left + proxy.left).toFloat(), marker.x, 1f)
            assertTrue(proxy.isSelected)
        }
    }
}

package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ShellDesign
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
        controller.pause().stop().destroy()
    }


    private fun frames(count: Int) {
        repeat(count) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }
    }

    private fun shell(width: Int, rtl: Boolean): ShellDesign {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = if (rtl) 2f else 1f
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
}

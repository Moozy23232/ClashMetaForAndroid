package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.service.model.AccessControlMode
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
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h900dp-mdpi")
class AccessListTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val scope = MainScope()
    private val samples = List(300) { i ->
        val label = listOf("Trail map", "Daylight", "Trail notes", "Calendar", "News reader",
            "Blue sky", "Journal", "Music", "Books", "A long app name for testing")
        val tint = intArrayOf(0xff467d68.toInt(), 0xffee8254.toInt(), 0xff7174bf.toInt())
        AppInfo("org.example.package$i", label.getOrElse(i) { "Example $i" },
            GradientDrawable().apply {
                cornerRadius = 12f
                setColor(tint[i % 3])
            }, 0, 0)
    }

    @After fun destroy() {
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private fun context(scale: Float, dark: Boolean): ContextThemeWrapper {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        return ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
    }

    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(170, TimeUnit.MILLISECONDS)

    private fun show(view: View, width: Int, rtl: Boolean = false) {
        view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        activity.setContentView(FrameLayout(activity).apply { addView(view, width, 720) })
        flush()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, 720)
    }

    private fun <T : View> View.child(id: Int): T = checkNotNull(findViewById<T>(id))

    @Test fun searchIsScopedCancellableAndRestoresTheOriginalScrollPosition() {
        val ctx = context(1f, true)
        val root = LayoutInflater.from(ctx).inflate(R.layout.design_access_control, null)
        val chosen = mutableSetOf("org.hidden", samples[1].packageName)
        val content = AccessList(root, scope, chosen, AccessControlMode.AcceptSelected, Dispatchers.Unconfined)
        val list = root.child<RecyclerView>(R.id.recycler_list)
        val manager = list.layoutManager as LinearLayoutManager
        val field = root.child<EditText>(R.id.access_query)
        val toggle = root.child<View>(R.id.access_apply)
        content.submit(samples)
        show(root, 390)
        manager.scrollToPositionWithOffset(86, -8)
        flush()
        assertEquals(86, manager.findFirstVisibleItemPosition())
        root.child<View>(R.id.search_view).performClick()
        field.setText("Daylight")
        field.setText("TRAIL example")
        assertFalse(toggle.isEnabled)
        manager.findViewByPosition(86)!!.performClick()
        assertEquals(setOf("org.hidden", samples[1].packageName), chosen)
        flush()
        assertEquals(2, list.adapter!!.itemCount)
        assertTrue(toggle.isEnabled)
        toggle.performClick()
        flush()
        assertEquals(setOf("org.hidden", samples[0].packageName, samples[1].packageName,
            samples[2].packageName), chosen)
        assertEquals(ctx.getString(R.string.access_clear_results), toggle.contentDescription)
        toggle.performClick()
        flush()
        assertEquals(setOf("org.hidden", samples[1].packageName), chosen)
        field.setText("absent")
        flush()
        assertFalse(toggle.isEnabled)
        assertTrue(root.child<View>(R.id.access_empty).isShown)
        field.setText("matching")
        assertTrue(content.dismiss())
        assertFalse(content.dismiss())
        flush()
        assertFalse(field.isShown)
        assertEquals(300, list.adapter!!.itemCount)
        assertEquals(86, manager.findFirstVisibleItemPosition())
        assertEquals(-8, manager.findViewByPosition(86)!!.top)
        root.child<View>(R.id.search_view).performClick()
        field.setText("trail")
        content.submit(samples.drop(2))
        flush()
        assertEquals(1, list.adapter!!.itemCount)
        assertEquals(samples[2].packageName, list.child<TextView>(R.id.app_package).text)
        root.child<View>(R.id.access_clear).performClick()
        flush()
        assertEquals(298, list.adapter!!.itemCount)
        assertTrue(content.dismiss())
    }

    @Test fun allowAllCanEditTheListAndExplainsWhenItWillApply() {
        for (dark in listOf(true, false)) {
            val ctx = context(2f, dark)
            val root = LayoutInflater.from(ctx).inflate(R.layout.design_access_control, null)
            val chosen = mutableSetOf<String>()
            val content = AccessList(root, scope, chosen, AccessControlMode.AcceptAll, Dispatchers.Unconfined)
            content.submit(samples)
            show(root, 320, rtl = !dark)
            val list = root.child<RecyclerView>(R.id.recycler_list)
            val mode = root.child<TextView>(R.id.access_mode)
            val hint = root.child<TextView>(R.id.access_hint)
            assertEquals(ctx.getString(R.string.access_mode_all), mode.text)
            assertEquals(ctx.getString(R.string.access_all_hint), hint.text)
            assertTrue(hint.isShown && hint.height >= hint.layout.height)
            assertTrue(mode.height >= mode.layout.height)
            assertTrue(list.childCount > 0 && list.bottom <= root.child<View>(R.id.access_status).top)
            list.getChildAt(0).performClick()
            assertEquals(1, chosen.size)
            assertEquals(ctx.getString(R.string.access_mode_all), mode.text)
            root.child<View>(R.id.search_view).performClick()
            flush()
            assertFalse(hint.isShown)
            assertTrue(mode.isShown)
            assertTrue(content.dismiss())
            flush()
            assertTrue(hint.isShown)
        }
    }

    @Test fun virtualizedRowsHaveReadableLabelsStateAndUnobstructedActions() {
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                val ctx = context(scale, dark)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_access_control, null)
                val chosen = mutableSetOf(samples[3].packageName)
                val content = AccessList(root, scope, chosen, AccessControlMode.DenySelected, Dispatchers.Unconfined)
                content.submit(samples)
                show(root, width, rtl)
                val list = root.child<RecyclerView>(R.id.recycler_list)
                val status = root.child<View>(R.id.access_status)
                assertFalse(root.child<View>(R.id.access_hint).isShown)
                assertEquals(ctx.getString(R.string.access_mode_deny), root.child<TextView>(R.id.access_mode).text)
                assertTrue(list.childCount in 1..15)
                assertTrue(list.bottom <= status.top && status.bottom <= root.height)
                val mode = root.child<TextView>(R.id.access_mode)
                assertEquals(mode.text.length, mode.layout.getLineEnd(mode.lineCount - 1))
                assertEquals(0, mode.layout.getEllipsisCount(mode.lineCount - 1))
                val row = list.getChildAt(0)
                assertTrue(row.height >= 72)
                assertEquals(48, row.child<View>(R.id.icon_view).width)
                for (id in listOf(R.id.title_view, R.id.app_package)) {
                    val text = row.child<TextView>(id)
                    assertTrue(text.width >= 80 && text.height >= text.layout.height)
                }
                for (id in listOf(R.id.search_view, R.id.menu_view, R.id.activity_bar_close_view)) {
                    val button = root.child<View>(id)
                    assertTrue(button.width >= 48 && button.height >= 48)
                }
                assertFalse(row.createAccessibilityNodeInfo().isChecked)
                row.performClick()
                assertTrue(row.createAccessibilityNodeInfo().isChecked)
                assertEquals(2, chosen.size)
                assertEquals(ctx.getString(R.string.access_count, 2), root.child<TextView>(R.id.access_count).text)
                val bitmap = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
                if (dir != null && dark && ((width == 390 && !rtl) || (width == 720 && rtl) || (width == 320 && !rtl))) {
                    val name = when {
                        width == 320 -> "access_large_ltr.png"
                        rtl -> "access_dark_rtl.png"
                        else -> "access_dark_ltr.png"
                    }
                    java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                }
                bitmap.recycle()
                root.child<View>(R.id.search_view).performClick()
                flush()
                assertTrue(root.child<EditText>(R.id.access_query).width >= 130)
                if (dir != null && dark && rtl && width == 720) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, 720)
                    val searchBmp = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(searchBmp))
                    java.io.FileOutputStream(java.io.File(dir, "access_search_dark_rtl.png")).use { out ->
                        searchBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    searchBmp.recycle()
                }
                assertTrue(content.dismiss())
                flush()
            }
        }
    }

    @Test fun bulkSelectionLeavesVisibleLabelsUntouchedAndRebindsNewPackages() {
        val ctx = context(1f, true)
        val root = LayoutInflater.from(ctx).inflate(R.layout.design_access_control, null)
        val chosen = mutableSetOf(samples[3].packageName)
        val content = AccessList(root, scope, chosen, AccessControlMode.AcceptSelected, Dispatchers.Unconfined)
        content.submit(samples)
        show(root, 390)
        val list = root.child<RecyclerView>(R.id.recycler_list)
        val mode = root.child<TextView>(R.id.access_mode)
        assertEquals(ctx.getString(R.string.access_mode_allow), mode.text)
        var writes = 0
        var countWrites = 0
        root.child<TextView>(R.id.access_count).doAfterTextChanged { countWrites++ }
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            row.child<TextView>(R.id.title_view).doAfterTextChanged { writes++ }
            row.child<TextView>(R.id.app_package).doAfterTextChanged { writes++ }
        }
        repeat(8) { index ->
            chosen.clear()
            chosen.add(samples[index % 2].packageName)
            content.refreshSelection()
            flush()
            for (i in 0..1) {
                val row = list.getChildAt(i)
                assertEquals(i == index % 2, row.createAccessibilityNodeInfo().isChecked)
                assertEquals(i == index % 2, row.child<ImageView>(R.id.switch_view).drawable != null)
            }
        }
        assertEquals(0, writes)
        assertEquals(0, countWrites)
        content.submit(samples.reversed())
        content.refreshSelection()
        flush()
        val first = list.getChildAt(0)
        assertEquals(samples.last().label, first.child<TextView>(R.id.title_view).text.toString())
        assertEquals(samples.last().packageName, first.child<TextView>(R.id.app_package).text.toString())
        assertFalse(first.createAccessibilityNodeInfo().isChecked)
        first.performClick()
        assertTrue(samples.last().packageName in chosen)
        assertEquals(1, countWrites)

        root.child<View>(R.id.search_view).performClick()
        root.child<EditText>(R.id.access_query).setText("Trail")
        flush()
        assertTrue(content.dismiss())
        flush()
        val restored = (list.layoutManager as LinearLayoutManager).findViewByPosition(0)!!
        val info = restored.createAccessibilityNodeInfo()
        assertEquals("android.widget.CheckBox", info.className.toString())
        assertTrue(info.isCheckable && info.isChecked)
        restored.performClick()
        assertFalse(restored.createAccessibilityNodeInfo().isChecked)
        assertFalse(samples.last().packageName in chosen)
    }
}

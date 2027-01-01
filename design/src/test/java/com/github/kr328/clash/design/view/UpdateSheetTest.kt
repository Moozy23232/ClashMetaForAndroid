package com.github.kr328.clash.design.view

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], qualifiers = "w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateSheetTest {
    private fun View.all(): List<View> = buildList {
        add(this@all)
        if (this@all is ViewGroup) for (index in 0 until childCount) addAll(getChildAt(index).all())
    }

    private fun verify(large: Boolean, night: Boolean, empty: Boolean = false) {
        val ctl = Robolectric.buildActivity(Activity::class.java)
        val host = ctl.get()
        if (large) RuntimeEnvironment.setFontScale(2f)
        host.setTheme(if (night) R.style.AppThemeDark else R.style.AppThemeLight)
        ctl.setup()
        val dialog = AppBottomSheetDialog(host)
        val events = mutableListOf<String>()
        try {
            val rows = if (empty) emptyList() else List(31) {
                UpdateSheet.Change(99L + it, "Fix #$it · 更新说明 ".repeat(3))
            }
            val sheet = UpdateSheet(host, 98, 129, "2027-01-01 12:35", "39.8 MiB", rows,
                partial = !empty, close = { events += "later" }, download = { events += "go" },
                skip = { events += "skip" })
            dialog.setDashboardContent(sheet)
            dialog.show()
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            assertTrue(dialog.isShowing)
            val views = sheet.all()
            val labels = views.filterIsInstance<TextView>()
            val notice = if (empty) R.string.update_no_notes else R.string.update_partial_notes
            assertTrue(labels.any { it.text == host.getString(notice) })
            assertTrue(labels.any { it.text.contains("39.8 MiB") })
            assertTrue(labels.any { it.text.contains("Alpha 98") && it.text.contains("Alpha 129") })
            val list = views.filterIsInstance<NestedScrollView>().single()
            assertTrue(list.height >= 48)
            if (!empty) {
                assertTrue(list.canScrollVertically(1))
                list.scrollTo(0, list.getChildAt(0).height)
                assertFalse(list.canScrollVertically(1))
                assertEquals(rows.map { it.title }, labels.map { it.text.toString() }.filter { it.startsWith("Fix #") })
            }
            val buttons = views.filterIsInstance<Button>()
            assertEquals(3, buttons.size)
            assertTrue(events.isEmpty())
            for (id in listOf(R.string.update_later, R.string.update_skip, R.string.update_download_install)) {
                val button = buttons.single { it.text.toString() == host.getString(id) }
                assertTrue(button.width >= 48 && button.height >= 48)
                assertTrue(button.performClick())
            }
            assertEquals(listOf("later", "skip", "go"), events)
        } finally {
            dialog.dismiss()
            ctl.pause().stop().destroy()
            if (large) RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun orderedScrollAndDistinctActions() = verify(false, false)
    @Test fun missingHistoryKeepsAllActions() = verify(false, true, empty = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h624dp-night-mdpi")
    fun narrowDoubleFont() = verify(true, true)

    @Test @Config(qualifiers = "ar-rEG-ldrtl-w390dp-h820dp-mdpi")
    fun rtlVersionsAndActions() = verify(false, false)

    @Test @Config(qualifiers = "en-rUS-w680dp-h320dp-land-mdpi")
    fun shortLandscapeScrollsActionsIntoView() = verify(true, false)
}

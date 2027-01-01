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
            val sheet = UpdateSheet(host, "Alpha 98", "2027-01-01 12:35 · abc1234") { events += it.name }
            sheet.render(UpdateSheet.Step.Available(
                UpdateSheet.Release(129, 1798806900000, 41733325, rows, partial = !empty)
            ))
            dialog.setDashboardContent(sheet)
            dialog.show()
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            assertTrue(dialog.isShowing)
            val views = sheet.all()
            val labels = views.filterIsInstance<TextView>()
            val notice = if (empty) R.string.update_no_notes else R.string.update_partial_notes
            assertTrue(labels.any { it.text == host.getString(notice) })
            assertTrue(labels.any { it.text.contains(String.format(java.util.Locale.getDefault(), "%.1f MiB", 39.8)) })
            assertTrue(labels.any { it.text.contains("Alpha 98") && it.text.contains("Alpha 129") })
            val list = views.filterIsInstance<NestedScrollView>().single()
            assertTrue(list.height >= 48)
            if (!empty) {
                assertTrue(list.canScrollVertically(1))
                list.scrollTo(0, list.getChildAt(0).height)
                assertFalse(list.canScrollVertically(1))
                val originals = rows.map { host.getString(R.string.update_original_note, it.title) }
                assertEquals(originals, labels.map { it.text.toString() }.filter { it.contains("Fix #") })
            }
            val buttons = views.filterIsInstance<Button>()
            assertEquals(3, buttons.size)
            assertTrue(events.isEmpty())
            for (id in listOf(R.string.update_later, R.string.update_skip, R.string.update_download_install)) {
                val button = buttons.single { it.text.toString() == host.getString(id) }
                assertTrue(button.width >= 48 && button.height >= 48)
                assertTrue(button.performClick())
            }
            assertEquals(listOf("Close", "Skip", "Download"), events)
        } finally {
            dialog.dismiss()
            ctl.pause().stop().destroy()
            if (large) RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun language(chinese: Boolean) {
        val ctl = Robolectric.buildActivity(Activity::class.java)
        val host = ctl.get()
        host.setTheme(R.style.AppThemeLight)
        ctl.setup()
        try {
            val sheet = UpdateSheet(host, "Alpha 100", "2027-01-01 12:35 · abc1234") {}
            val translated = UpdateSheet.Change(101, "Update (#42)", "修复更新提示", "Fix update notices")
            val original = UpdateSheet.Change(102, "More changes (#43)")
            sheet.render(UpdateSheet.Step.Available(
                UpdateSheet.Release(102, 1798806900000, 41733325, listOf(translated, original), false)
            ))
            val lines = sheet.all().filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue((if (chinese) translated.zh else translated.en).orEmpty() in lines)
            assertFalse((if (chinese) translated.en else translated.zh).orEmpty() in lines)
            assertFalse(translated.title in lines)
            assertTrue(host.getString(R.string.update_original_note, original.title).orEmpty() in lines)
        } finally {
            ctl.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h820dp-mdpi")
    fun englishHistory() = language(false)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h624dp-night-mdpi")
    fun chineseHistory() = language(true)

    @Test @Config(qualifiers = "zh-rTW-w390dp-h820dp-mdpi")
    fun regionalChineseHistory() = language(true)

    @Test fun oneCardKeepsBuildDetailsAndProgressViewsAcrossManualStates() {
        val ctl = Robolectric.buildActivity(Activity::class.java)
        val host = ctl.get()
        host.setTheme(R.style.AppThemeDark)
        ctl.setup()
        val dialog = AppBottomSheetDialog(host)
        val actions = mutableListOf<UpdateSheet.Action>()
        val stamp = "2027-01-01 12:35 · abc1234"
        val sheet = UpdateSheet(host, "Alpha 98", stamp) { actions += it }
        val release = UpdateSheet.Release(129, 1798806900000, 4_194_304, emptyList(), true)
        fun show(step: UpdateSheet.Step) {
            sheet.render(step)
            shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
            assertTrue(dialog.isShowing)
            val text = sheet.all().filterIsInstance<TextView>()
            assertTrue(text.any { it.text == stamp })
            assertTrue(text.any { it.text.contains("Alpha 98") })
        }
        fun click(label: Int) {
            val button = sheet.all().filterIsInstance<Button>().single { it.text == host.getString(label) }
            assertTrue(button.performClick())
        }
        try {
            sheet.render(UpdateSheet.Step.CheckAgain)
            dialog.setDashboardContent(sheet)
            dialog.show()
            show(UpdateSheet.Step.CheckAgain)
            click(R.string.check_update)
            show(UpdateSheet.Step.Checking)
            show(UpdateSheet.Step.Current)
            click(R.string.ok)
            show(UpdateSheet.Step.Permission(release))
            click(R.string.update_open_settings)
            show(UpdateSheet.Step.Downloading(release, 0))
            val initial = sheet.all()
            val bar = initial.filterIsInstance<android.widget.ProgressBar>().single()
            show(UpdateSheet.Step.Downloading(release, release.size / 2))
            assertEquals(50, bar.progress)
            assertEquals(initial, sheet.all())
            show(UpdateSheet.Step.Downloading(release, release.size + 1))
            assertEquals(100, bar.progress)
            click(R.string.update_cancel_download)
            show(UpdateSheet.Step.Notice(R.string.update_changed, retry = true))
            click(R.string.update_retry)
            show(UpdateSheet.Step.Verified(release))
            show(UpdateSheet.Step.Handoff(release, failed = true))
            click(R.string.update_open_release)
            show(UpdateSheet.Step.Handoff(release, failed = true, browserMissing = true))
            val labels = sheet.all().filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(host.getString(R.string.update_link_failed) in labels)
            assertFalse(host.getString(R.string.update_open_release) in labels)
            click(R.string.update_install)
            show(UpdateSheet.Step.Handoff(release, failed = false))
            click(R.string.close)
            assertEquals(listOf("Check", "Close", "Settings", "Close", "Check", "Releases", "Install", "Close"),
                actions.map { it.name })
        } finally {
            dialog.dismiss()
            ctl.pause().stop().destroy()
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

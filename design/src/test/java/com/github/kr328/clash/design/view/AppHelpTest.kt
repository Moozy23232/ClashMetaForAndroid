package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.design.AppSettingsDesign
import com.github.kr328.clash.design.HelpDesign
import com.github.kr328.clash.design.model.Behavior
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.preference.switch
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.service.PreferenceProvider
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w390dp-h844dp-mdpi")
class AppHelpTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val scope = MainScope()
    private val ui by lazy { UiStore(activity) }
    private val service by lazy { ServiceStore(activity) }
    private lateinit var page: AppSettingsDesign

    @Before fun setup() {
        Global.init(activity.application)
        activity.setTheme(R.style.AppThemeLight)
        Robolectric.setupContentProvider(PreferenceProvider::class.java, Authorities.SETTINGS_PROVIDER)
    }

    @After fun destroy() {
        if (::page.isInitialized) page.cancel()
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private fun await(condition: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Preference binding timed out")
    }

    private fun sections(view: View): List<SettingsSection> = when (view) {
        is SettingsSection -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { sections(view.getChildAt(it)) }
        else -> emptyList()
    }

    private val hidden = mutableListOf<Boolean>()
    private val behavior = object : Behavior { override var autoRestart = false }

    private fun show(running: Boolean): List<SettingsSection> {
        page = AppSettingsDesign(activity, ui, service, behavior, running) { hidden.add(it) }
        activity.setContentView(page.root)
        val groups = sections(page.root)
        assertEquals(listOf(1, 3, 2), groups.map { it.childCount })
        await { groups.all { section -> (0 until section.childCount).all {
            section.getChildAt(it).hasOnClickListeners()
        } } }
        return groups
    }

    @Test fun appPreferencesKeepLaunchAndRecentsActionsIndependent() {
        ui.hideAppIcon = false
        ui.hideFromRecents = false
        service.dynamicNotification = false
        val (behaviorGroup, appearance, notifications) = show(false)
        assertTrue(hidden.isEmpty())
        behaviorGroup.getChildAt(0).performClick()
        await { behavior.autoRestart }
        val hideIcon = appearance.getChildAt(1)
        repeat(2) { hideIcon.performClick() }
        await { hidden.size == 2 }
        assertEquals(listOf(true, false), hidden)
        assertFalse(ui.hideAppIcon)
        assertTrue(page.requests.tryReceive().isFailure)
        appearance.getChildAt(2).performClick()
        await { page.requests.tryReceive().getOrNull() == AppSettingsDesign.Request.ReCreateAllActivities }
        assertTrue(ui.hideFromRecents)
        notifications.getChildAt(1).performClick()
        await { service.dynamicNotification }
    }

    @Test fun runningLocksOnlyTrafficSwitchInServiceGroup() {
        service.dynamicNotification = true
        val group = show(true).last()
        val channel = group.getChildAt(0)
        val traffic = group.getChildAt(1)
        assertTrue(channel.isClickable && channel.isEnabled)
        assertFalse(traffic.isClickable || traffic.isEnabled)
        assertEquals(activity.getString(R.string.show_traffic_locked),
            checkNotNull(traffic.findViewById<TextView>(R.id.summary_view)).text.toString())
        traffic.performClick()
        assertTrue(traffic.createAccessibilityNodeInfo().isChecked)
        assertTrue(service.dynamicNotification)
    }

    @Test fun helpKeepsTheFourOriginalDestinationsAndOnlyOpensOnTap() {
        val opened = mutableListOf<Uri>()
        val help = HelpDesign(activity) { opened.add(it) }
        try {
            activity.setContentView(help.root)
            val groups = sections(help.root)
            assertEquals(listOf(2, 2), groups.map { it.childCount })
            assertTrue(opened.isEmpty())
            val destinations = listOf(R.string.clash_wiki_url, R.string.clash_meta_wiki_url,
                R.string.clash_meta_core_url, R.string.meta_github_url)
            destinations.forEachIndexed { index, id ->
                val row = groups[index / 2].getChildAt(index % 2)
                val hint = checkNotNull(row.findViewById<TextView>(R.id.summary_view)).text.toString()
                val uri = Uri.parse(activity.getString(id))
                assertTrue(hint.replace("\u200B", "").startsWith(checkNotNull(uri.host)))
                assertFalse(hint.contains("://"))
                assertTrue(row.performClick())
                assertEquals(index + 1, opened.size)
                assertEquals(uri, opened.last())
            }
        } finally {
            help.cancel()
        }
    }

    @Test fun launcherCallbackUsesCommittedValuesWithoutASecondRead() {
        val reads = AtomicInteger()
        val unblock = CountDownLatch(1)
        val writes = CopyOnWriteArrayList<Boolean>()
        val store = object {
            var enabled: Boolean
                get() { reads.incrementAndGet(); return false }
                set(value) {
                    check(Looper.myLooper() != Looper.getMainLooper())
                    unblock.await(2, TimeUnit.SECONDS)
                    writes.add(value)
                }
        }
        val committed = mutableListOf<Boolean>()
        val screen = scope.preferenceScreen(activity) {
            switch(store::enabled, onCommitted = {
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                committed.add(it)
            })
        }
        activity.setContentView(screen.root)
        val row = sections(screen.root).single().getChildAt(0)
        await { row.hasOnClickListeners() }
        try {
            repeat(3) { row.performClick() }
            assertTrue(committed.isEmpty())
            assertTrue(writes.isEmpty())
        } finally {
            unblock.countDown()
        }
        await { committed.size == 3 }
        assertEquals(listOf(true, false, true), committed)
        assertEquals(listOf(true, false, true), writes.toList())
        assertEquals(1, reads.get())
    }

    @Test fun dumpDarkSettingsAndHelpIfRequested() {
        val dir = System.getProperty("cmfa.screenshotDir") ?: return
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(R.style.AppThemeDark)
        fun save(view: View, name: String) {
            val bmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val typed = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                canvas.drawColor(typed.data)
            } else {
                canvas.drawColor(0xFF141218.toInt())
            }
            view.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 390, 844)
            view.draw(canvas)
            java.io.File(dir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val groups = show(false)
        assertTrue(groups.isNotEmpty())
        save(page.root, "app_settings_dark_ltr.png")
        page.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        save(page.root, "app_settings_dark_rtl.png")

        activity.setTitle(R.string.help)
        val help = HelpDesign(activity) {}
        try {
            activity.setContentView(help.root)
            shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
            save(help.root, "help_dark_ltr.png")
            help.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
            save(help.root, "help_dark_rtl.png")
        } finally {
            help.cancel()
        }
    }
}

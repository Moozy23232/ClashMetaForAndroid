package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.design.NetworkSettingsDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.preference.switch
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.resolveThemedColor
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w390dp-h844dp-mdpi")
class NetworkSettingsTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val scope = MainScope()
    private val ui by lazy { UiStore(activity) }
    private val service by lazy { ServiceStore(activity) }
    private lateinit var page: NetworkSettingsDesign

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

    private fun show(running: Boolean): List<SettingsSection> {
        page = NetworkSettingsDesign(activity, ui, service, running)
        activity.setContentView(page.root)
        val groups = sections(page.root)
        assertEquals(listOf(1, if (Build.VERSION.SDK_INT >= 29) 6 else 5, 2), groups.map { it.childCount })
        await { groups.all { section -> (0 until section.childCount).all {
            section.getChildAt(it).hasOnClickListeners()
        } } }
        return groups
    }

    @Test @Config(sdk = [28, 35])
    fun switchingDoesNotOverwriteDisabledValuesAndOpensTheRealAccessRoute() {
        ui.enableVpn = false
        service.allowIpv6 = true
        val (master, vpn, access) = show(false)
        val toggle = master.getChildAt(0)
        val ipv6 = vpn.getChildAt(3)
        assertFalse(ipv6.isClickable || ipv6.isEnabled || access.getChildAt(0).isClickable)
        ipv6.performClick()
        assertTrue(service.allowIpv6)
        assertTrue(toggle.createAccessibilityNodeInfo().isCheckable)
        assertFalse(toggle.createAccessibilityNodeInfo().isChecked)
        toggle.performClick()
        assertTrue(toggle.createAccessibilityNodeInfo().isChecked)
        assertTrue(ipv6.isEnabled && access.getChildAt(0).isClickable)
        ipv6.performClick()
        await { ui.enableVpn && !service.allowIpv6 }
        toggle.performClick()
        await { !ui.enableVpn }
        assertFalse(ipv6.isEnabled || access.getChildAt(0).isEnabled)
        access.getChildAt(1).performClick()
        assertEquals(NetworkSettingsDesign.Request.StartAccessControlList, page.requests.tryReceive().getOrNull())
    }

    @Test fun runningDoesNotReenableRowsAfterAsyncBindOrObscureTheAppList() {
        service.tunStackMode = "future"
        val (master, vpn, access) = show(true)
        val stack = vpn.getChildAt(vpn.childCount - 1)
        assertEquals(activity.getString(R.string.unavailable),
            checkNotNull(stack.findViewById<TextView>(R.id.summary_view)).text.toString())
        val note = checkNotNull(page.root.findViewById<TextView>(R.id.tips))
        assertEquals(activity.getString(R.string.options_unavailable), note.text.toString())
        for (row in listOf(master.getChildAt(0), vpn.getChildAt(0), stack, access.getChildAt(0))) {
            assertFalse(row.isEnabled || row.isFocusable || row.isClickable)
            row.performClick()
        }
        assertEquals("future", service.tunStackMode)
        assertTrue(ui.enableVpn)
        access.getChildAt(1).performClick()
        assertEquals(NetworkSettingsDesign.Request.StartAccessControlList, page.requests.tryReceive().getOrNull())
    }

    @Test fun oneReadAndOrderedWritesWithSlowStorage() {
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
        val observed = mutableListOf<Boolean>()
        val screen = scope.preferenceScreen(activity) {
            switch(store::enabled, onChecked = { observed.add(it) })
        }
        activity.setContentView(screen.root)
        val row = sections(screen.root).single().getChildAt(0)
        await { row.hasOnClickListeners() }
        try {
            repeat(3) { row.performClick() }
            assertEquals(listOf(false, true, false, true), observed)
            assertTrue(writes.isEmpty())
        } finally {
            unblock.countDown()
        }
        await { writes.size == 3 }
        assertEquals(listOf(true, false, true), writes.toList())
        assertEquals(1, reads.get())
    }

    @Test fun darkLtrAndRtlRenderCleanly() {
        val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() } ?: return
        val outDir = File(dir).apply { mkdirs() }
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(R.style.AppThemeDark)
        ui.enableVpn = true
        for (rtl in listOf(false, true)) {
            val (master, vpn, access) = show(false)
            page.root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            page.root.measure(
                View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY),
            )
            page.root.layout(0, 0, 390, 844)
            assertEquals(1, master.childCount)
            assertTrue(vpn.childCount >= 5 && access.childCount == 2)
            val bmp = Bitmap.createBitmap(390, 844, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(activity.resolveThemedColor(R.attr.dashBackground))
            page.root.draw(canvas)
            val name = if (rtl) "network_settings_dark_rtl.png" else "network_settings_dark_ltr.png"
            File(outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
    }
}

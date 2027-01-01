package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.SettingsDesign
import com.github.kr328.clash.design.SettingsDesign.Request
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.preference.category
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.service.clash.module.StaticNotificationModule
import com.github.kr328.clash.service.model.AccessControlMode
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.Locale
import java.util.concurrent.TimeUnit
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
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class ToolsHubTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @After fun destroy() {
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

    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.MILLISECONDS)

    private fun show(view: View, width: Int, rtl: Boolean = false) {
        view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        activity.setContentView(FrameLayout(activity).apply { addView(view, width, 820) })
        flush()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, 820)
    }

    private fun children(view: View): List<View> = if (view is ViewGroup)
        listOf(view) + (0 until view.childCount).flatMap { children(view.getChildAt(it)) } else listOf(view)

    private fun <T : View> View.required(id: Int): T = checkNotNull(findViewById<T>(id))

    private fun checkInk(view: TextView) {
        val layout = checkNotNull(view.layout)
        assertTrue(view.width > 40 && view.height >= layout.height)
        for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
    }

    private val values = SettingsDesign.Values(
        true, true, "mixed", AccessControlMode.AcceptSelected, false,
        true, (512L shl 32) or 1024L, 2
    )

    @Test fun entryRowsForwardExactlyOneActionIncludingAfterRefresh() {
        val ctx = context(1f, true)
        val hub = SettingsDesign(ctx)
        hub.setTabTitle()
        hub.refreshDevice(DarkMode.Auto)
        hub.refresh(values)
        hub.refreshDevice(DarkMode.Auto)
        hub.refresh(values)
        show(hub.root, 390)
        val destinations = listOf(
            R.id.tool_requests to Request.OpenRequests,
            R.id.tool_open_providers to Request.OpenProviders,
            R.id.tool_open_logs to Request.OpenLogs,
            R.id.tool_traffic to Request.OpenTraffic,
            R.id.tool_start_network to Request.StartNetwork,
            R.id.tool_dns to Request.StartDns,
            R.id.tool_access to Request.StartAccess,
            R.id.tool_start_override to Request.StartOverride,
            R.id.tool_start_meta_feature to Request.StartMetaFeature,
            R.id.tool_theme to Request.ChooseTheme,
            R.id.tool_notifications to Request.OpenNotifications,
            R.id.tool_start_app to Request.StartApp,
            R.id.tool_open_help to Request.OpenHelp,
            R.id.tool_open_about to Request.OpenAbout,
            R.id.tool_check_update to Request.CheckUpdate,
        )
        for ((id, request) in destinations) {
            val row = hub.root.required<View>(id)
            assertTrue(row.isShown && row.performClick())
            assertEquals(request, hub.requests.tryReceive().getOrNull())
            assertTrue(hub.requests.tryReceive().isFailure)
        }
        val language = hub.root.required<View>(R.id.tool_language)
        assertEquals(Build.VERSION.SDK_INT >= 33, language.isShown)
        if (language.isShown) {
            language.performClick()
            assertEquals(Request.OpenLanguage, hub.requests.tryReceive().getOrNull())
        }
        val speed = hub.root.required<View>(R.id.tool_speed)
        val toggle = speed.required<SwitchMaterial>(R.id.switch_view)
        assertTrue(toggle.isChecked)
        assertFalse(speed.isEnabled)
        speed.performClick()
        assertTrue(hub.requests.tryReceive().isFailure)
        fun detail(id: Int) = hub.root.required<View>(id).required<TextView>(R.id.summary_view).text
        assertEquals(ctx.getString(R.string.allow_selected_apps), detail(R.id.tool_access))
        assertTrue(detail(R.id.tool_dns).contains(ctx.getString(R.string.disabled)))
        hub.refreshDevice(DarkMode.ForceLight)
        hub.refresh(values.copy(running = false, showSpeed = false, dns = null))
        flush()
        assertFalse(hub.root.required<View>(R.id.tool_open_providers).isShown)
        assertEquals(ctx.getString(R.string.stopped), detail(R.id.tool_traffic))
        assertEquals(ctx.getString(R.string.always_light), detail(R.id.tool_theme))
        assertTrue(detail(R.id.tool_dns).contains(ctx.getString(R.string.tools_use_profile)))
        assertTrue(speed.isEnabled)
        assertFalse(toggle.isChecked)
        speed.performClick()
        assertEquals(Request.ToggleSpeed, hub.requests.tryReceive().getOrNull())
        assertTrue(hub.requests.tryReceive().isFailure)
        assertFalse(toggle.isChecked) // Display changes only after reading back the store.
        hub.refresh(values.copy(running = false, showSpeed = true))
        assertTrue(toggle.isChecked)
        hub.unavailable()
        flush()
        assertFalse(speed.isEnabled)
        assertEquals(ctx.getString(R.string.unavailable), detail(R.id.tool_dns))
        assertEquals(ctx.getString(R.string.always_light), detail(R.id.tool_theme))
        assertTrue(detail(R.id.tool_notifications).isNotBlank())
        hub.refreshDevice(DarkMode.Auto)
        hub.refresh(values)
        flush()
        assertEquals(ctx.getString(R.string.tools_when_stopped), detail(R.id.tool_speed))
    }

    @Test fun trafficSnapshotShowsSeparateTotalsAndClosesOnLeave() {
        activity.setTheme(R.style.AppThemeDark)
        val hub = SettingsDesign(activity)
        val total = (4096L shl 32) or 2048L
        hub.showTraffic(1L, total)
        flush()
        val dialog = checkNotNull(ShadowDialog.getLatestDialog())
        assertTrue(dialog.isShowing)
        val message = checkNotNull(dialog.findViewById<TextView>(android.R.id.message)).text
        assertTrue(message.contains(total.trafficTotal()))
        hub.closeTraffic()
        flush()
        assertFalse(dialog.isShowing)
    }

    @Test fun dnsShortcutScrollsOnceBelowTheToolbarAndOrdinaryOverrideStaysAtTop() {
        val scope = MainScope()
        try {
            for (direct in listOf(false, true)) {
                val ctx = context(2f, true)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_settings_overide, null)
                val scroll = root.required<ObservableScrollView>(R.id.scroll_root)
                val frame = root.required<FrameLayout>(R.id.content)
                val inset = 31 + ctx.resources.getDimensionPixelSize(R.dimen.toolbar_height)
                frame.setPadding(0, inset, 0, 0)
                val screen = scope.preferenceScreen(ctx) {
                    this.root.addView(View(ctx), ViewGroup.LayoutParams.MATCH_PARENT, 1000)
                    category(R.string.dns, focusIn = scroll.takeIf { direct })
                    this.root.addView(View(ctx), ViewGroup.LayoutParams.MATCH_PARENT, 1300)
                }
                frame.addView(screen.root)
                show(root, 320, rtl = true)
                root.viewTreeObserver.dispatchOnPreDraw()
                val heading = screen.root.getChildAt(1)
                if (direct) {
                    assertEquals(inset, screen.root.top + heading.top - scroll.scrollY)
                } else assertEquals(0, scroll.scrollY)
                scroll.scrollTo(0, 10)
                root.viewTreeObserver.dispatchOnPreDraw()
                assertEquals(10, scroll.scrollY)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun themePickerUsesTheStoredSelectionAndOnlyCommitsChanges() {
        activity.setTheme(R.style.AppThemeLight)
        val hub = SettingsDesign(activity)
        val changes = mutableListOf<DarkMode>()
        for (target in listOf(DarkMode.ForceDark, DarkMode.Auto)) {
            hub.chooseTheme(DarkMode.ForceDark) { changes.add(it) }
            flush()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val options = dialog.listView
            assertEquals(DarkMode.ForceDark.ordinal, options.checkedItemPosition)
            val index = target.ordinal
            assertTrue(options.performItemClick(options.getChildAt(index), index, options.getItemIdAtPosition(index)))
            flush()
            assertFalse(dialog.isShowing)
        }
        assertEquals(listOf(DarkMode.Auto), changes)
    }

    @Test fun fullToolsColumnFitsAndScrollsInBothDirections() {
        StaticNotificationModule.createNotificationChannel(activity)
        for (dark in listOf(true, false)) for (rtl in listOf(false, true))
            for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
                val ctx = context(scale, dark)
                val hub = SettingsDesign(ctx)
                hub.setTabTitle()
                hub.setBuildInfo("Alpha · 2026-09-01 · abc1234")
                hub.setUpdateAvailable(true)
                hub.refreshDevice(DarkMode.Auto)
                hub.refresh(values)
                val root = hub.root
                show(root, width, rtl)
                val scroll = root.required<ObservableScrollView>(R.id.scroll_root)
                val body = scroll.getChildAt(0)
                assertEquals(4, children(body).filterIsInstance<SettingsSection>().size)
                children(body).filterIsInstance<SettingsSection>().forEach { group ->
                    for (row in (0 until group.childCount).map(group::getChildAt).filter { it.isShown }) {
                        assertTrue(row.height >= 48)
                        checkInk(row.required(R.id.title_view))
                        val detail = row.required<TextView>(R.id.summary_view)
                        if (detail.isShown) checkInk(detail)
                    }
                }
                assertTrue(root.required<View>(R.id.tool_check_update).required<View>(R.id.available_badge).isShown)
                val image = Bitmap.createBitmap(body.width, body.height, Bitmap.Config.ARGB_8888)
                body.draw(Canvas(image))
                val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
                if (dir != null && dark && ((width == 390 && !rtl) || (width == 720 && rtl) || (width == 320 && !rtl))) {
                    val name = when {
                        width == 320 -> "tools_large_ltr.png"
                        rtl -> "tools_dark_rtl.png"
                        else -> "tools_dark_ltr.png"
                    }
                    val full = Bitmap.createBitmap(body.width, body.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(full)
                    root.background?.let { it.setBounds(0, 0, body.width, body.height); it.draw(canvas) }
                    body.draw(canvas)
                    java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                        full.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    full.recycle()
                }
                image.recycle()
                scroll.scrollTo(0, body.height)
                flush()
                assertTrue(scroll.scrollY > 0)
                scroll.scrollTo(0, 0)
                assertEquals(0, scroll.scrollY)
            }
    }
}

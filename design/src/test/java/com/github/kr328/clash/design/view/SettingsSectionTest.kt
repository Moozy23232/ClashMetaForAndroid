package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.preference.Preference
import com.github.kr328.clash.design.preference.TipsPreference
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.util.applyTabTitle
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.switchmaterial.SwitchMaterial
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
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class SettingsSectionTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val scope = MainScope()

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

    @Test fun toolsKeepTheirActionsAndUpdateBadgeAcrossWidthsAndProviderChanges() {
        val entries = listOf(
            Triple(R.id.tool_requests, R.string.requests_title, R.drawable.ic_tool_requests),
            Triple(R.id.tool_open_providers, R.string.providers, R.drawable.ic_baseline_swap_vertical_circle),
            Triple(R.id.tool_open_logs, R.string.logs, R.drawable.ic_baseline_assignment),
            Triple(R.id.tool_traffic, R.string.tools_traffic, R.drawable.ic_tools_traffic),
            Triple(R.id.tool_start_network, R.string.network, R.drawable.ic_baseline_dns),
            Triple(R.id.tool_dns, R.string.dns, R.drawable.ic_tools_dns),
            Triple(R.id.tool_access, R.string.tools_access, R.drawable.ic_baseline_apps),
            Triple(R.id.tool_start_override, R.string.override, R.drawable.ic_baseline_extension),
            Triple(R.id.tool_start_meta_feature, R.string.meta_features, R.drawable.ic_baseline_meta),
            Triple(R.id.tool_language, R.string.tools_language, R.drawable.ic_tools_language),
            Triple(R.id.tool_theme, R.string.tools_theme, R.drawable.ic_baseline_brightness_4),
            Triple(R.id.tool_notifications, R.string.service_notification_settings, R.drawable.ic_tools_bell),
            Triple(R.id.tool_start_app, R.string.app, R.drawable.ic_baseline_settings),
            Triple(R.id.tool_open_help, R.string.help, R.drawable.ic_baseline_help_center),
            Triple(R.id.tool_open_about, R.string.about, R.drawable.ic_baseline_info),
            Triple(R.id.tool_check_update, R.string.check_update, R.drawable.ic_baseline_cloud_download),
        )
        assertEquals(16, entries.size)
        for (dark in listOf(true, false)) for (rtl in listOf(false, true))
            for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
                val ctx = context(scale, dark)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_settings, null)
                val labels = mutableListOf<Int>()
                root.required<ActivityBarLayout>(R.id.activity_bar_layout).applyTabTitle(ctx, R.string.dash_tools)
                for ((id, text, image) in entries) {
                    val row = root.required<ViewGroup>(id)
                    row.required<TextView>(R.id.title_view).setText(text)
                    row.required<ImageView>(R.id.icon_view).setImageResource(image)
                    val update = id == R.id.tool_check_update
                    row.required<View>(R.id.available_badge).visibility = if (update) View.VISIBLE else View.GONE
                    row.required<TextView>(R.id.summary_view).apply {
                        visibility = if (update) View.VISIBLE else View.GONE
                        if (update) this.text = "Alpha · 2026-09-01 · abc1234"
                    }
                    row.setOnClickListener { labels += id }
                }
                show(root, width, rtl)
                val sections = children(root).filterIsInstance<SettingsSection>()
                assertEquals(4, sections.size)
                sections.forEach(::checkOutline)
                for ((id, _, _) in entries) {
                    val row = root.required<ViewGroup>(id)
                    val title = row.required<TextView>(R.id.title_view)
                    val icon = row.required<View>(R.id.icon_view)
                    assertTrue(row.height >= 53 && row.isClickable && row.isFocusable)
                    assertTrue(icon.width == 24 && icon.height == 24)
                    checkInk(title)
                    row.performClick()
                }
                assertEquals(entries.map { it.first }, labels)
                val requests = root.required<View>(R.id.tool_requests)
                val provider = root.required<View>(R.id.tool_open_providers)
                val logs = root.required<View>(R.id.tool_open_logs)
                assertEquals(0, requests.top)
                assertEquals(requests.bottom, provider.top)
                assertEquals(provider.bottom, logs.top)
                provider.visibility = View.GONE
                flush()
                assertEquals(requests.bottom, logs.top)
                checkOutline(logs.parent as SettingsSection)
                val update = root.required<ViewGroup>(R.id.tool_check_update)
                val badge = update.required<View>(R.id.available_badge)
                assertTrue(badge.isShown && badge.width > 0)
                checkInk(update.required(R.id.summary_view))
                if (!dark) {
                    provider.visibility = View.VISIBLE
                    flush()
                    assertEquals(provider.bottom, logs.top)
                }
                if (android.os.Build.VERSION.SDK_INT == 35 && dark && rtl && width == 390) {
                    System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { dir ->
                        provider.visibility = View.VISIBLE
                        val bar = root.required<ActivityBarLayout>(R.id.activity_bar_layout)
                        bar.setBackgroundColor(ctx.resolveThemedColor(R.attr.dashBackground))
                        val scroll = root.required<android.widget.ScrollView>(R.id.scroll_root)
                        val content = scroll.getChildAt(0)
                        val prevPad = intArrayOf(content.paddingLeft, content.paddingTop, content.paddingRight, content.paddingBottom)
                        content.setPadding(0, ctx.resources.getDimensionPixelSize(R.dimen.toolbar_height), 0, ctx.dp(24))
                        flush()
                        root.measure(
                            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY),
                        )
                        root.layout(0, 0, width, 820)
                        scroll.scrollTo(0, (content.height - scroll.height).coerceAtLeast(0))
                        val shot = Bitmap.createBitmap(width, 820, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(shot)
                        canvas.drawColor(ctx.resolveThemedColor(R.attr.dashBackground))
                        root.draw(canvas)
                        java.io.File(dir).apply { mkdirs() }
                            .resolve("tools_update_badge_dark_rtl.png")
                            .outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        shot.recycle()
                        content.setPadding(prevPad[0], prevPad[1], prevPad[2], prevPad[3])
                        scroll.scrollTo(0, 0)
                        bar.background = null
                    }
                }
                val bitmap = Bitmap.createBitmap(width, 820, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                bitmap.recycle()
                badge.visibility = View.GONE
                assertFalse(badge.isShown)
            }
    }

    private fun checkOutline(section: SettingsSection) {
        val outline = android.graphics.Outline()
        section.background.setBounds(0, 0, section.width, section.height)
        section.outlineProvider.getOutline(section, outline)
        assertTrue(section.clipToOutline)
        assertEquals(22f, outline.radius, 0.1f)
        assertTrue(section.height > 2 * outline.radius)
    }

    @Test fun appSectionsShareTheToolsOutlineForSingleAndMultipleRows() {
        for (dark in listOf(true, false)) for (rtl in listOf(true, false)) {
            val ctx = context(if (rtl) 2f else 1f, dark)
            val inflater = LayoutInflater.from(ctx)
            val prefs = scope.preferenceScreen(ctx) {
                fun heading(label: Int) = beginSection(inflater.inflate(R.layout.preference_category, root, false).apply {
                    required<TextView>(R.id.text_view).setText(label)
                })
                fun item(icon: Int, title: Int, detail: Int, toggle: Boolean = true) {
                    val layout = if (toggle) R.layout.preference_switch else R.layout.preference_clickable
                    val entry = inflater.inflate(layout, root, false)
                    entry.required<View>(R.id.icon_view).setBackgroundResource(icon)
                    entry.required<TextView>(R.id.title_view).setText(title)
                    entry.required<TextView>(R.id.summary_view).setText(detail)
                    append(object : Preference { override val view = entry })
                }
                heading(R.string.behavior)
                item(R.drawable.ic_baseline_restore, R.string.auto_restart, R.string.allow_clash_auto_restart)
                heading(R.string.interface_)
                item(R.drawable.ic_baseline_brightness_4, R.string.dark_mode, R.string.follow_system_android_10, false)
                item(R.drawable.ic_baseline_hide, R.string.hide_app_icon_title, R.string.hide_app_icon_desc)
                item(R.drawable.ic_baseline_stack, R.string.hide_from_recents_title, R.string.hide_from_recents_desc)
                heading(R.string.service)
                item(R.drawable.ic_baseline_domain, R.string.service_notification_settings,
                    R.string.service_notification_settings_desc, false)
                item(R.drawable.ic_baseline_domain, R.string.show_traffic, R.string.show_traffic_summary)
            }
            prefs.root.setBackgroundColor(ctx.resolveThemedColor(R.attr.dashBackground))
            val width = if (rtl) 320 else 390
            val scroll = android.widget.ScrollView(ctx).apply { addView(prefs.root) }
            show(scroll, width, rtl)
            val groups = children(prefs.root).filterIsInstance<SettingsSection>()
            assertEquals(listOf(1, 3, 2), groups.map { it.childCount })
            for (group in groups) {
                checkOutline(group)
                for (i in 0 until group.childCount) {
                    val row = group.getChildAt(i)
                    assertTrue(row.height >= 53)
                    checkInk(row.required(R.id.title_view))
                    checkInk(row.required(R.id.summary_view))
                }
            }
            val page = Bitmap.createBitmap(width, prefs.root.height, Bitmap.Config.ARGB_8888)
            prefs.root.draw(Canvas(page))
            page.recycle()
        }
    }

    @Test fun switchesKeepTheirOwnValueAndTheDividerStartsAtTheVisibleTitle() {
        for (rtl in listOf(false, true)) for (dark in listOf(true, false)) {
            val ctx = context(if (rtl) 2f else 1f, dark)
            val inflater = LayoutInflater.from(ctx)
            val clickable = inflater.inflate(R.layout.preference_clickable, null)
            val toggle = inflater.inflate(R.layout.preference_switch, null)
            val tip = inflater.inflate(R.layout.preference_tips, null)
            val switch = toggle.required<SwitchMaterial>(R.id.switch_view)
            var taps = 0
            val item = object : Preference { override val view = toggle }
            val prefs = scope.preferenceScreen(ctx) {
                beginSection(inflater.inflate(R.layout.preference_category, root, false).apply {
                    required<TextView>(R.id.text_view).setText(R.string.settings)
                })
                append(object : Preference { override val view = clickable })
                append(item)
                append(object : TipsPreference {
                    override val view = tip
                    override var text: CharSequence? = null
                })
            }
            val section = prefs.root.getChildAt(1) as SettingsSection
            assertSame(prefs.root, tip.parent)
            assertEquals(2, section.childCount)
            val title = toggle.required<TextView>(R.id.title_view)
            title.setText(R.string.network)
            toggle.required<TextView>(R.id.summary_view).text = "Example setting with a longer description"
            clickable.required<TextView>(R.id.title_view).setText(R.string.app)
            toggle.setOnClickListener { taps++; switch.toggle() }
            show(prefs.root, 320, rtl)
            assertFalse(switch.isClickable)
            val initial = switch.isChecked
            toggle.performClick()
            assertEquals(!initial, switch.isChecked)
            assertEquals(1, taps)
            item.enabled = false
            assertFalse(toggle.isEnabled || toggle.isClickable)
            item.enabled = true
            for (icons in listOf(true, false)) {
                for (row in listOf(clickable, toggle)) {
                    row.required<View>(R.id.icon_view).visibility = if (icons) View.VISIBLE else View.GONE
                }
                flush()
                checkInk(title)
                checkInk(toggle.required(R.id.summary_view))
                val region = android.graphics.Rect()
                title.getDrawingRect(region)
                section.offsetDescendantRectToMyCoords(title, region)
                val inset = if (icons) 56 else 16
                assertEquals(inset, if (rtl) section.width - region.right else region.left)
                val sample = Bitmap.createBitmap(section.width, section.height, Bitmap.Config.ARGB_8888)
                section.draw(Canvas(sample))
                fun pixel(distance: Int) = sample.getPixel(if (rtl) section.width - distance else distance, toggle.top)
                assertEquals(ctx.resolveThemedColor(R.attr.dashCardStroke), pixel(inset + 4))
                assertNotEquals(ctx.resolveThemedColor(R.attr.dashCardStroke), pixel(inset - 4))
                sample.recycle()
            }
            assertEquals(!initial, switch.isChecked)
        }
    }
}

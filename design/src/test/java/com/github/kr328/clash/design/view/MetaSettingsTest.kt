package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.design.MetaFeatureSettingsDesign
import com.github.kr328.clash.design.R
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
import org.robolectric.shadows.ShadowApplication
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
class MetaSettingsTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(R.style.AppThemeDark)
    }.setup()
    private val activity = controller.get()
    private lateinit var screen: MetaFeatureSettingsDesign
    private val root get() = screen.root
    private val config = ConfigurationOverride()

    @After fun close() {
        if (::screen.isInitialized) screen.cancel()
        controller.pause().stop().destroy()
    }

    private fun all(v: View): List<View> = if (v is ViewGroup)
        listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
    private fun <T : View> View.child(id: Int) = checkNotNull(findViewById<T>(id))
    private fun sections() = all(root).filterIsInstance<SettingsSection>()
    private fun row(title: Int): View = sections().flatMap { group ->
        (0 until group.childCount).map(group::getChildAt)
    }.single { it.child<TextView>(R.id.title_view).text == root.context.getString(title) }
    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.MILLISECONDS)

    private fun open() {
        activity.setTheme(R.style.AppThemeLight)
        activity.setTitle(R.string.meta_features)
        screen = MetaFeatureSettingsDesign(activity, config)
        activity.setContentView(root)
        flush()
    }

    @Test fun formSettlesBeforeTheFirstFrameAndActionsStayReachable() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
            if (::screen.isInitialized) screen.cancel()
            val context = ContextThemeWrapper(activity.createConfigurationContext(
                Configuration(activity.resources.configuration).apply {
                    fontScale = scale
                    screenWidthDp = width
                    setLocale(if (width == 720) Locale.US else Locale.SIMPLIFIED_CHINESE)
                }), if (width == 390) R.style.AppThemeLight else R.style.AppThemeDark)
            screen = MetaFeatureSettingsDesign(context, config)
            root.layoutDirection = if (width == 720) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            activity.setContentView(root)
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, 844)
            }
            layout()
            val groups = sections()
            assertEquals(listOf(4, 4, 6, 4, 4, 2), groups.map { it.childCount })
            val positions = groups.map { it.top }
            for (group in groups) for (i in 0 until group.childCount) {
                val field = group.getChildAt(i)
                assertTrue(field.hasOnClickListeners() && field.height >= 48)
                val title = field.child<TextView>(R.id.title_view)
                val value = field.child<TextView>(R.id.summary_view)
                assertTrue(title.width > 0 && value.width > 0)
                assertTrue(value.text.isNotBlank())
                assertTrue(title.bottom <= value.top || title.right <= value.left || value.right <= title.left)
                assertEquals(0, title.layout.getEllipsisCount(title.lineCount - 1))
            }
            val algorithm = row(R.string.age_key_type_hybrid).child<TextView>(R.id.title_view)
            if (width == 390) assertEquals(1, algorithm.lineCount)
            if (width == 320 && algorithm.lineCount > 1) {
                assertEquals("MLKEM768-", algorithm.text.substring(0, algorithm.layout.getLineEnd(0)).trimEnd('\u200B'))
            }
            flush()
            layout()
            if (android.os.Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.let { dir ->
                val name = when (width) {
                    320 -> "meta_settings_dark_large.png"
                    720 -> "meta_settings_dark_rtl.png"
                    else -> null
                }
                if (name != null) {
                    val bmp = android.graphics.Bitmap.createBitmap(width, 844, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bmp)
                    val typed = android.util.TypedValue()
                    if (context.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                        canvas.drawColor(typed.data)
                    } else {
                        canvas.drawColor(0xFF141218.toInt())
                    }
                    root.draw(canvas)
                    java.io.File(dir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle()
                }
            }
            assertEquals(positions, groups.map { it.top })
            val scroll = root.child<ScrollView>(R.id.scroll_root)
            scroll.scrollTo(0, Int.MAX_VALUE / 4)
            val rect = android.graphics.Rect()
            val last = row(R.string.age_key_type_hybrid)
            assertTrue(last.getLocalVisibleRect(rect))
            assertEquals(last.height, rect.height())
        }
    }

    private fun select(title: Int, index: Int) {
        assertTrue(row(title).performClick())
        flush()
        val popup = ShadowApplication.getInstance().latestPopupWindow
        val list = all(popup.contentView).filterIsInstance<ListView>().single()
        list.performItemClick(list.getChildAt(index), index, list.adapter.getItemId(index))
        flush()
    }

    @Test fun snifferGateCoversEveryGroupWithoutDestroyingTheHiddenValues() {
        config.sniffer.enable = false
        config.sniffer.sniff.http.ports = listOf("8080", "8090")
        config.sniffer.overrideDestination = true
        config.sniffer.forceDomain = listOf("example.invalid")
        config.findProcessMode = ConfigurationOverride.FindProcessMode.Strict
        open()
        fun verify(active: Boolean) {
            val allFields = sections().flatMap { group -> (0 until group.childCount).map(group::getChildAt) }
            for ((index, field) in allFields.withIndex()) {
                val enabled = index !in 5..17 || active
                assertEquals(enabled, field.isEnabled)
                assertEquals(enabled, field.isClickable)
            }
            assertEquals(listOf("8080", "8090"), config.sniffer.sniff.http.ports)
            assertEquals(true, config.sniffer.overrideDestination)
            assertEquals(listOf("example.invalid"), config.sniffer.forceDomain)
            assertEquals(ConfigurationOverride.FindProcessMode.Strict, config.findProcessMode)
        }
        verify(false)
        select(R.string.strategy, 1)
        assertEquals(true, config.sniffer.enable)
        verify(true)
        select(R.string.strategy, 2)
        assertEquals(false, config.sniffer.enable)
        verify(false)
        select(R.string.strategy, 0)
        assertNull(config.sniffer.enable)
        verify(true)
    }

    @Test fun geoButtonsAndResetKeepTheirOriginalDispatch() {
        open()
        for ((id, request) in listOf(
            R.string.import_geoip_file to MetaFeatureSettingsDesign.Request.ImportGeoIp,
            R.string.import_geosite_file to MetaFeatureSettingsDesign.Request.ImportGeoSite,
            R.string.import_country_file to MetaFeatureSettingsDesign.Request.ImportCountry,
            R.string.import_asn_file to MetaFeatureSettingsDesign.Request.ImportASN
        )) {
            assertTrue(row(id).performClick())
            assertEquals(request, screen.requests.tryReceive().getOrNull())
        }
        assertTrue(root.child<View>(R.id.clear_view).performClick())
        assertEquals(MetaFeatureSettingsDesign.Request.ResetOverride, screen.requests.tryReceive().getOrNull())
    }
}

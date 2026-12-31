package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.design.OverrideSettingsDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.preference.NullableTextAdapter
import com.github.kr328.clash.design.preference.editableText
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.util.applyTabTitle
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
import org.robolectric.shadows.ShadowDialog
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
class OverrideSettingsTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var screen: OverrideSettingsDesign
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

    private fun open(dns: Boolean) {
        activity.setTheme(R.style.AppThemeLight)
        activity.setTitle(R.string.override)
        screen = OverrideSettingsDesign(activity, config, focusDns = dns)
        activity.setContentView(root)
    }

    @Test fun dnsIsAtTheToolbarOnFirstDrawAndStaysThereWithoutLateValueRows() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for ((width, scale) in listOf(390 to 1f, 320 to 2f, 720 to 1.3f)) {
            if (::screen.isInitialized) screen.cancel()
            val context = ContextThemeWrapper(activity.createConfigurationContext(
                Configuration(activity.resources.configuration).apply {
                    fontScale = scale
                    screenWidthDp = width
                    setLocale(if (width == 720) Locale.US else Locale.SIMPLIFIED_CHINESE)
                }), if (width == 390) R.style.AppThemeLight else R.style.AppThemeDark)
            config.dns.listen = "[2001:db8:0000:0000:0000:0000:0000:0001]:5353"
            config.secret = "fixture-only"
            screen = OverrideSettingsDesign(context, config, focusDns = true)
            root.layoutDirection = if (width == 720) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            activity.setContentView(root)
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, 844)
            }
            layout()
            val groups = sections()
            assertEquals(listOf(5, 3, 5, 4, 7, 4, 2, 4), groups.map { it.childCount })
            for (group in groups) for (i in 0 until group.childCount) {
                val field = group.getChildAt(i)
                assertTrue(field.hasOnClickListeners() && field.height >= 48)
                val title = field.child<TextView>(R.id.title_view)
                val value = field.child<TextView>(R.id.summary_view)
                assertTrue(value.text.isNotBlank())
                assertTrue(title.width > 0 && value.width > 0)
                assertTrue(title.bottom <= value.top || title.right <= value.left || value.right <= title.left)
            }
            assertEquals(context.getString(R.string.override_secret_set),
                row(R.string.secret).child<TextView>(R.id.summary_view).text)
            val heading = all(root).filterIsInstance<TextView>().single {
                it.id == R.id.text_view && it.text == context.getString(R.string.dns)
            }
            val scroll = root.child<ScrollView>(R.id.scroll_root)
            root.viewTreeObserver.dispatchOnPreDraw()
            val first = heading.top
            assertEquals(first, scroll.scrollY)
            flush()
            layout()
            if (android.os.Build.VERSION.SDK_INT == 35 && width == 720) System.getProperty("cmfa.screenshotDir")?.let { dir ->
                val bmp = Bitmap.createBitmap(width, 844, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val typed = android.util.TypedValue()
                if (context.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                    canvas.drawColor(typed.data)
                } else {
                    canvas.drawColor(0xFF141218.toInt())
                }
                root.draw(canvas)
                java.io.File(dir, "override_settings_dark_rtl.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            assertEquals(first, heading.top)
            assertEquals(first, scroll.scrollY)
            assertEquals("fixture-only", config.secret)
        }
    }

    @Test fun scrolledContentCannotChangeAnyToolbarPixel() {
        open(true)
        flush()
        val bar = root.child<View>(R.id.activity_bar_layout)
        fun paint(underlay: Int) = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(underlay)
            bar.draw(Canvas(it))
        }
        val light = paint(Color.WHITE)
        val dark = paint(Color.BLACK)
        assertTrue(light.sameAs(dark))
        light.recycle()
        dark.recycle()
    }

    @Test fun realStrategyMenuReenablesDnsWithoutResettingItsValues() {
        config.dns.enable = false
        config.dns.nameServer = listOf("192.0.2.1")
        open(true)
        flush()
        val server = row(R.string.name_server)
        assertFalse(server.isEnabled || server.isClickable)
        row(R.string.strategy).performClick()
        flush()
        val popup = ShadowApplication.getInstance().latestPopupWindow
        val list = all(popup.contentView).filterIsInstance<ListView>().single()
        assertEquals(3, list.count)
        list.performItemClick(list.getChildAt(1), 1, list.adapter.getItemId(1))
        flush()
        assertEquals(true, config.dns.enable)
        assertTrue(server.isEnabled && server.isClickable)
        assertEquals(listOf("192.0.2.1"), config.dns.nameServer)
        root.child<View>(R.id.clear_view).performClick()
        assertEquals(OverrideSettingsDesign.Request.ResetOverride, screen.requests.tryReceive().getOrNull())
    }

    @Test fun portEditorCommitsLocallyAndResetRestoresInheritance() {
        open(false)
        flush()
        val field = row(R.string.http_port)
        fun edit(button: Int) {
            field.performClick()
            flush()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            checkNotNull(dialog.findViewById<EditText>(R.id.text_field)).setText("8090")
            dialog.getButton(button).performClick()
            flush()
        }
        edit(AlertDialog.BUTTON_NEGATIVE)
        assertNull(config.httpPort)
        edit(AlertDialog.BUTTON_POSITIVE)
        assertEquals(8090, config.httpPort)
        assertEquals("8090", field.child<TextView>(R.id.summary_view).text.toString())
        edit(AlertDialog.BUTTON_NEUTRAL)
        assertNull(config.httpPort)
        assertEquals(activity.getString(R.string.dont_modify), field.child<TextView>(R.id.summary_view).text)
    }

    @Test fun embeddedTabsRestoreTheSameFadeAfterStandaloneSetup() {
        open(true)
        flush()
        val bar = root.child<ActivityBarLayout>(R.id.activity_bar_layout)
        for (id in listOf(R.string.profiles, R.string.dash_tools, R.string.proxy)) {
            bar.applyTabTitle(activity, id)
            val image = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
            bar.background.setBounds(0, 0, bar.width, bar.height)
            bar.background.draw(Canvas(image))
            assertTrue(Color.alpha(image.getPixel(0, 0)) > 240)
            assertTrue(Color.alpha(image.getPixel(0, bar.height - 1)) < 20)
            image.recycle()
        }
    }

    @Test fun persistedTextReadsAndConvertsOffMainThroughTheRealEditor() {
        open(false)
        val main = Looper.getMainLooper().thread
        val calls = ConcurrentLinkedQueue<String>()
        fun record(operation: String) {
            calls.add(if (Thread.currentThread() === main) "main-$operation" else operation)
        }
        val stored = object {
            var port = "8080"
                get() { record("get"); return field }
                set(value) { record("set"); field = value }
        }
        val converter = object : NullableTextAdapter<String> {
            override fun from(value: String): String {
                record("from")
                return value
            }
            override fun to(text: String?): String {
                record("to")
                return text.orEmpty()
            }
        }
        val persisted = screen.preferenceScreen(activity) {
            editableText(stored::port, converter, R.string.http_port)
        }
        activity.setContentView(persisted.root)
        val field = all(persisted.root).filterIsInstance<SettingsSection>().single().getChildAt(0)
        fun awaitText(expected: String) {
            val summary = field.child<TextView>(R.id.summary_view)
            repeat(150) {
                flush()
                if (summary.text.toString() == expected) return
                Thread.sleep(5)
            }
            assertEquals(expected, summary.text.toString())
        }
        awaitText("8080")
        field.performClick()
        flush()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        checkNotNull(dialog.findViewById<EditText>(R.id.text_field)).setText("8090")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        awaitText("8090")
        assertEquals(listOf("get", "from", "to", "set", "from"), calls.toList())
    }
}

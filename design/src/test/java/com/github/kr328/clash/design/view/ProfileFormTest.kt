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
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.text.method.PasswordTransformationMethod
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.applyDashHeaderScrim
import com.github.kr328.clash.service.model.Profile
import com.google.android.material.switchmaterial.SwitchMaterial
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
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h960dp-mdpi")
class ProfileFormTest {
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
        assertTrue("Clipped label: ${view.text}", view.width > 0 && view.height >= layout.height)
        for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
    }

    private val sample = Profile(
        UUID(10, 20), "Home", Profile.Type.Url, "https://example.invalid/feed", false, 3_600_000,
        0L, 0L, 0L, 0L, 0L, true, false
    )

    @Test fun realFieldsFitAcrossWidthsAndRetainKeyboardAndFileActions() {
        for (dark in listOf(true, false)) for (rtl in listOf(false, true))
            for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
                val ctx = context(scale, dark)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_properties, null)
                val form = root.required<ProfileForm>(R.id.form)
                val close = root.required<ImageButton>(R.id.activity_bar_close_view)
                val save = root.required<ImageButton>(R.id.profile_form_save)
                val toolbar = root.required<ActivityBarLayout>(R.id.activity_bar_layout)
                toolbar.applyDashHeaderScrim()
                children(toolbar).filterIsInstance<ProgressBar>().single().visibility = View.GONE
                form.bind(sample)
                var browsed = 0
                form.openFiles = { browsed++ }
                show(root, width, rtl)
                assertTrue(close.width == 48 && save.width == 48 && close.height == 48 && save.height == 48)
                assertTrue(close.x >= width - 64 && close.x > save.x)
                val title = children(toolbar).filterIsInstance<TextView>().single()
                assertEquals(width / 2, title.left + title.width / 2)
                val fields = children(form).filterIsInstance<EditText>()
                assertEquals(4, fields.size)
                for (field in fields) {
                    assertTrue("field width at $width: ${field.width}", field.width >= 100)
                    assertTrue(field.height >= 48)
                    assertTrue(field.isFocusable)
                }
                val labels = children(form).filterIsInstance<TextView>().filter { it.id == R.id.title_view }
                labels.forEach { checkInk(it) }
                val files = (labels.last().parent.parent as View)
                assertTrue(files.isClickable && files.height >= 48)
                files.performClick()
                assertEquals(1, browsed)
                form.lock(true)
                assertFalse(files.isEnabled || fields.any { it.isEnabled })
                form.lock(false)
                assertTrue(files.isEnabled && fields.all { it.isEnabled })
                assertEquals(sample, form.read(true))
                val bitmap = Bitmap.createBitmap(width, 820, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val typed = android.util.TypedValue()
                if (ctx.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                    canvas.drawColor(typed.data)
                } else {
                    canvas.drawColor(0xFF141218.toInt())
                }
                root.draw(canvas)
                if (android.os.Build.VERSION.SDK_INT == 35 && dark && width == 390) {
                    System.getProperty("cmfa.screenshotDir")?.let { dir ->
                        val name = if (rtl) "profile_form_dark_rtl.png" else "profile_form_dark_ltr.png"
                        java.io.File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
                bitmap.recycle()
            }
    }

    @Test fun snapshotsGuardInvalidContentAndKeepTheIntervalUntilChanged() {
        val ctx = context(1f, false)
        val form = ProfileForm(ctx)
        form.validateSecret = { it.isEmpty() || it == "fixture" }
        val original = sample.copy(interval = 3_600_002)
        form.bind(original)
        show(form, 390)
        val (name, url, key, minutes) = children(form).filterIsInstance<EditText>()
        val auto = children(form).filterIsInstance<SwitchMaterial>().single()
        assertFalse(form.dirty)
        assertEquals(original, form.read(true))
        name.setText(" ")
        assertTrue(form.dirty)
        assertNull(form.read(false))
        assertNull(form.read(true))
        assertTrue(name.hasFocus())
        name.setText("Work")
        for (bad in listOf("file:///invalid", "https://", "https://bad host/")) {
            url.setText(bad)
            assertNull(form.read(true))
            assertTrue(url.hasFocus())
        }
        url.setText("https://example.invalid/work")
        key.setText("invalid")
        assertNull(form.read(true))
        assertTrue(key.hasFocus())
        key.setText("fixture")
        val result = checkNotNull(form.read(true))
        assertEquals(original.copy(name = "Work", source = url.text.toString(), ageSecretKey = "fixture"), result)
        for (value in listOf("", "0", "14", Long.MAX_VALUE.toString(), "999999999999999999999")) {
            minutes.setText(value)
            assertNull(form.read(false))
            assertNull(form.read(true))
        }
        minutes.setText("15")
        assertEquals(900_000L, form.read(false)?.interval)
        auto.performClick()
        assertEquals(0L, form.read(true)?.interval)
        assertFalse(minutes.isShown)
        auto.performClick()
        assertEquals(900_000L, form.read(true)?.interval)
        key.setText("")
        assertNull(checkNotNull(form.read(false)).ageSecretKey)
        assertEquals("fixture", result.ageSecretKey)
    }

    @Test fun protectedFieldsRemaskAndTypeRestrictionsSurviveRebinding() {
        val form = ProfileForm(context(1f, true))
        val original = sample.copy(ageSecretKey = "fixture")
        form.bind(original)
        show(form, 390)
        val (_, url, key, minutes) = children(form).filterIsInstance<EditText>()
        val buttons = children(form).filterIsInstance<ImageButton>()
        assertEquals(2, buttons.size)
        for ((button, field) in buttons.zip(listOf(url, key))) {
            assertTrue(field.transformationMethod is PasswordTransformationMethod)
            assertFalse(field.isSaveEnabled)
            field.setSelection(1, 3)
            button.performClick()
            assertNull(field.transformationMethod)
            assertEquals(1, field.selectionStart)
            assertEquals(3, field.selectionEnd)
            form.onWindowFocusChanged(false)
            assertTrue(field.transformationMethod is PasswordTransformationMethod)
        }
        val external = original.copy(type = Profile.Type.External, source = "content://fixture")
        form.bind(external)
        assertFalse(url.isShown)
        assertEquals("", url.text.toString())
        assertTrue(minutes.isShown)
        minutes.setText("30")
        assertEquals(external.copy(interval = 1_800_000), form.read(true))
        val file = original.copy(type = Profile.Type.File, source = "", interval = 0)
        form.bind(file)
        assertFalse(url.isShown || minutes.isShown)
        assertFalse(form.dirty)
        assertEquals(file, form.read(false))
        form.bind(sample.copy(interval = 0))
        assertTrue(url.isShown)
        assertFalse(minutes.isShown)
        children(form).filterIsInstance<SwitchMaterial>().single().performClick()
        assertTrue(minutes.isShown)
        assertNull(form.read(true))
    }
}

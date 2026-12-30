package com.github.kr328.clash.design.view

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.view.DisplayCutout
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsCompat
import com.github.kr328.clash.common.compat.isSystemBarsTranslucentCompat
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.RequestsDesign
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 31, 35], qualifiers = "w390dp-h820dp-mdpi")
class RequestsInsetsTest {
    @Suppress("DEPRECATION")
    private fun host(dark: Boolean, rtl: Boolean, consume: Boolean = true,
                     run: (View, RequestsDesign) -> Unit) {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = controller.get()
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        controller.setup()
        try {
            activity.window.isSystemBarsTranslucentCompat = true
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val decor = activity.window.decorView
            decor.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val page = RequestsDesign(activity)
            // A sub-decor can consume the entire dispatch before it reaches the page.
            val content = if (!consume) page.root else FrameLayout(activity).apply {
                setOnApplyWindowInsetsListener { _, raw ->
                    WindowInsetsCompat.CONSUMED.toWindowInsets() ?: raw.consumeSystemWindowInsets()
                }
                addView(page.root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            activity.setContentView(content)
            shadowOf(Looper.getMainLooper()).idle()
            run(decor, page)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Suppress("DEPRECATION")
    private fun frame(decor: View, width: Int, height: Int, top: Int, nav: Int,
                      ime: Int = 0, left: Int = 0, right: Int = 0, notch: Int = 0) {
        val cutout = if (left + notch == 0) null
            else DisplayCutout(Rect(left, notch, 0, 0), listOf(Rect(0, 0, maxOf(left, 1), maxOf(notch, 1))))
        val raw = WindowInsets.Builder()
        if (Build.VERSION.SDK_INT >= 30) {
            raw.setInsets(WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, top, 0, 0))
            raw.setInsets(WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, right, nav))
            raw.setInsets(WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, ime))
            raw.setVisible(WindowInsets.Type.ime(), ime > 0)
            raw.setInsets(WindowInsets.Type.displayCutout(), android.graphics.Insets.of(left, notch, 0, 0))
        } else {
            raw.setStableInsets(android.graphics.Insets.of(0, top, right, nav))
            raw.setSystemWindowInsets(android.graphics.Insets.of(0, top, right, maxOf(nav, ime)))
        }
        raw.setDisplayCutout(cutout)
        val insets = raw.build()
        repeat(2) {
            decor.dispatchApplyWindowInsets(insets)
            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, width, height)
        }
    }

    private fun checkSafe(page: RequestsDesign, left: Int, top: Int, right: Int, bottom: Int) {
        val root = page.root
        val bar = root.getChildAt(0) as ViewGroup
        assertTrue(bar.isShown)
        val pos = IntArray(2)
        bar.getLocationInWindow(pos)
        assertEquals(top, pos[1])
        assertEquals(left, pos[0])
        assertEquals(root.rootView.width - right, pos[0] + bar.width)
        assertEquals(page.context.getString(R.string.requests_title), (bar.getChildAt(1) as TextView).text)
        for (i in 0 until bar.childCount) {
            val v = bar.getChildAt(i)
            assertTrue(v.isShown && v.top >= 0 && v.left >= 0 && v.right <= bar.width)
        }
        checkSearch(page, bottom)
    }

    private fun checkSearch(page: RequestsDesign, bottom: Int) {
        val root = page.root
        val search = checkNotNull(root.findViewById<EditText>(R.id.requests_search))
        val field = search.parent as View
        assertTrue(search.isShown && search.height >= 48)
        val pos = IntArray(2)
        field.getLocationInWindow(pos)
        assertEquals(root.rootView.height - bottom - 10, pos[1] + field.height)
        assertTrue(field.left >= root.paddingLeft && field.right <= root.width - root.paddingRight)
    }

    @Test fun statusCutoutGestureKeysImeAndRestoreAreAppliedOnce() {
        host(dark = true, rtl = false) { decor, page ->
            frame(decor, 390, 820, 34, 16, notch = 47)
            checkSafe(page, 0, 47, 0, 16)
            val search = checkNotNull(page.root.findViewById<EditText>(R.id.requests_search))
            assertTrue(search.requestFocus())
            search.setText("example")
            frame(decor, 390, 820, 34, 16, ime = 310, notch = 47)
            checkSearch(page, 310)
            frame(decor, 390, 820, 34, 16, ime = 260, notch = 47)
            checkSearch(page, 260)
            assertTrue(search.hasFocus())
            assertEquals("example", search.text.toString())
            frame(decor, 390, 820, 34, 48)
            checkSafe(page, 0, 34, 0, 48)
            frame(decor, 390, 820, 0, 0)
            checkSafe(page, 0, 0, 0, 0)
            assertTrue(page.requests.tryReceive().isFailure)
        }
    }

    @Test fun alreadyResizedContentOnlyReservesTheRemainingEdges() {
        host(dark = true, rtl = false) { decor, page ->
            val content = page.root.parent as ViewGroup
            content.setPadding(0, 30, 0, 48)
            frame(decor, 390, 820, 30, 48)
            checkSafe(page, 0, 30, 0, 48)
            checkNotNull(page.root.findViewById<EditText>(R.id.requests_search)).requestFocus()
            content.setPadding(0, 30, 0, 280)
            frame(decor, 390, 820, 30, 48, ime = 296)
            checkSafe(page, 0, 30, 0, 296)
            content.setPadding(0, 0, 0, 0)
            frame(decor, 390, 820, 30, 48)
            checkSafe(page, 0, 30, 0, 48)
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi", fontScale = 2f)
    fun normalSubDecorAndLargeTextKeepSearchAndToolbarInBounds() {
        host(dark = false, rtl = false, consume = false) { decor, page ->
            assertTrue(page.context.resources.configuration.fontScale >= 1.9f)
            frame(decor, 320, 640, 36, 48)
            checkSafe(page, 0, 36, 0, 48)
            val search = checkNotNull(page.root.findViewById<EditText>(R.id.requests_search))
            search.requestFocus()
            frame(decor, 320, 640, 36, 48, ime = 270)
            checkSafe(page, 0, 36, 0, 270)
            assertTrue(search.isShown && search.hasFocus())
            frame(decor, 320, 640, 36, 16)
            checkSafe(page, 0, 36, 0, 16)
        }
    }

    @Test @Config(qualifiers = "w820dp-h390dp-land-mdpi")
    fun sideCutoutAndNavigationStayOnPhysicalEdgesInRtl() {
        host(dark = false, rtl = true) { decor, page ->
            frame(decor, 820, 390, 26, 0, left = 42, right = 48)
            checkSafe(page, 42, 26, 48, 0)
            checkNotNull(page.root.findViewById<EditText>(R.id.requests_search)).requestFocus()
            frame(decor, 820, 390, 26, 0, ime = 210, left = 42, right = 48)
            checkSearch(page, 210)
            frame(decor, 820, 390, 26, 0, left = 42, right = 48)
            checkSafe(page, 42, 26, 48, 0)
        }
    }
}

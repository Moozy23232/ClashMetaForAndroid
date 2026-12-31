package com.github.kr328.clash.design.view

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.view.DisplayCutout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.common.compat.isSystemBarsTranslucentCompat
import com.github.kr328.clash.design.ObservedConnection
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.RequestScreen
import com.github.kr328.clash.design.RequestsDesign
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun consumedDispatchBetweenKeyboardFramesDoesNotMoveSearchOrRestoreControls() {
        host(dark = false, rtl = false) { decor, page ->
            val search = checkNotNull(page.root.findViewById<EditText>(R.id.requests_search))
            val record = checkNotNull(page.root.findViewById<View>(R.id.requests_record))
            frame(decor, 320, 640, 36, 48)
            search.requestFocus()
            search.setText("news")
            frame(decor, 320, 640, 36, 48, ime = 270)
            checkSafe(page, 0, 36, 0, 270)
            assertFalse(record.isShown)
            val consumed = checkNotNull(WindowInsetsCompat.CONSUMED.toWindowInsets())
            assertTrue(consumed.isConsumed)
            decor.dispatchApplyWindowInsets(consumed)
            decor.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 320, 640)
            checkSafe(page, 0, 36, 0, 270)
            assertFalse(record.isShown)
            frame(decor, 320, 640, 36, 48, ime = 294)
            checkSafe(page, 0, 36, 0, 294)
            frame(decor, 320, 640, 0, 0)
            checkSafe(page, 0, 0, 0, 0)
            assertTrue(record.isShown)
            assertEquals("news", search.text.toString())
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

    @Test @Config(qualifiers = "w320dp-h408dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortWindowWithoutKeyboardKeepsSessionControls() {
        host(dark = true, rtl = false) { decor, page ->
            val record = checkNotNull(page.root.findViewById<View>(R.id.requests_record))
            val ended = checkNotNull(page.root.findViewById<View>(R.id.requests_ended))
            val results = checkNotNull(page.root.findViewById<View>(R.id.requests_list))
            page.show(RequestScreen("active", remaining = 30_000))
            frame(decor, 320, 408, 36, 48)
            checkSafe(page, 0, 36, 0, 48)
            assertTrue("Split-screen must not hide recording", record.isShown && record.width >= 48)
            assertTrue(ended.isShown && results.height >= 48)
            frame(decor, 320, 640, 36, 48, ime = 270)
            checkSearch(page, 270)
            assertTrue(results.height >= 112)
            val proxy = checkNotNull(page.root.findViewById<View>(R.id.requests_proxy))
            proxy.performClick()
            frame(decor, 320, 408, 36, 48)
            assertTrue(record.isShown && ended.isShown && results.height >= 48)
            val actual = Rect()
            assertTrue(proxy.isSelected && proxy.getGlobalVisibleRect(actual))
            assertEquals(proxy.width, actual.width())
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

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi", fontScale = 2f)
    fun keyboardSearchShowsAMatchAndRestoresHeadingsUnlessTheReaderMoved() {
        host(dark = true, rtl = false) { decor, page ->
            val search = checkNotNull(page.root.findViewById<EditText>(R.id.requests_search))
            val list = checkNotNull(page.root.findViewById<RecyclerView>(R.id.requests_list))
            val manager = list.layoutManager as LinearLayoutManager
            val rows = List(20) { n ->
                ObservedConnection("r$n", 1000L + n, 2000L, "news.example", "", 443, "TCP",
                    "", -1, "News", null, "", "", listOf("DIRECT"), ObservedConnection.Route.DIRECT,
                    100, 100, 0, 0)
            }
            fun settle(ime: Int) {
                repeat(6) {
                    shadowOf(Looper.getMainLooper()).idleFor(48, TimeUnit.MILLISECONDS)
                    frame(decor, 320, 640, 36, 48, ime)
                    Thread.sleep(8)
                }
            }
            val snapshot = RequestScreen("a", ended = rows, remaining = 99_000)
            page.show(snapshot)
            settle(0)
            checkNotNull(page.root.findViewById<View>(R.id.requests_ended)).performClick()
            assertTrue(search.requestFocus())
            settle(270)
            search.setText("news")
            settle(270)
            checkSafe(page, 0, 36, 0, 270)
            assertEquals(2, manager.findFirstVisibleItemPosition())
            val newest = rows.first().copy(id = "new", host = "news-latest.example", start = 120_000, seen = 120_020)
            page.show(snapshot.copy(remaining = 98_000, ended = listOf(newest) + rows))
            settle(270)
            assertEquals(2, manager.findFirstVisibleItemPosition())
            val matches = ArrayList<View>()
            list.findViewsWithText(matches, "news-latest.example", View.FIND_VIEWS_WITH_TEXT)
            assertEquals(1, matches.size)
            settle(0)
            assertEquals(0, manager.findFirstVisibleItemPosition())
            checkSafe(page, 0, 36, 0, 48)

            settle(270)
            assertEquals("Reopening the keyboard with the same query", 2, manager.findFirstVisibleItemPosition())
            search.setText("new")
            settle(270)
            search.text.clear()
            settle(270)
            assertEquals(0, manager.findFirstVisibleItemPosition())
            search.setText("news")
            settle(270)
            assertEquals(2, manager.findFirstVisibleItemPosition())
            manager.scrollToPositionWithOffset(7, -10)
            settle(270)
            settle(0)
            assertEquals(7, manager.findFirstVisibleItemPosition())
            assertTrue(page.requests.tryReceive().isFailure)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wrappedFiltersRemainSeparateTouchTargetsAboveTheKeyboard() {
        host(dark = true, rtl = false) { decor, page ->
            val search = checkNotNull(page.root.findViewById<EditText>(R.id.requests_search))
            val sort = checkNotNull(page.root.findViewById<View>(R.id.requests_sort))
            val filters = listOf(R.id.requests_all, R.id.requests_direct,
                R.id.requests_proxy, R.id.requests_unknown).map {
                checkNotNull(page.root.findViewById<TextView>(it))
            }
            val entries = List(1024) { n ->
                ObservedConnection("id$n", 1000L + n, 2000L, "media.example", "", 443, "TCP",
                    "", -1, "News", null, "", "", listOf("sample"), ObservedConnection.Route.values()[n % 3],
                    100, 100, 0, 0)
            }
            fun settle(ime: Int) {
                repeat(5) {
                    shadowOf(Looper.getMainLooper()).idleFor(48, TimeUnit.MILLISECONDS)
                    frame(decor, 320, 640, 36, 48, ime)
                    Thread.sleep(8)
                }
            }
            fun bounds(v: View) = Rect().apply {
                assertTrue(v.getGlobalVisibleRect(this))
                assertEquals(v.width, width())
                assertEquals(v.height, height())
                assertTrue(width() >= 48 && height() >= 48)
                if (v is TextView) assertEquals(0, v.layout.getEllipsisCount(0))
            }
            fun checkGrid() {
                val rects = (filters + sort).map(::bounds)
                for (i in rects.indices) for (j in 0 until i) {
                    assertFalse(Rect.intersects(rects[i], rects[j]))
                }
                assertEquals(rects[0].centerX(), rects[2].centerX())
                assertEquals(rects[1].centerX(), rects[3].centerX())
                assertTrue(rects[0].bottom <= rects[2].top)
            }
            fun tap(v: View) {
                val box = bounds(v)
                val now = android.os.SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, box.exactCenterX(), box.exactCenterY(), 0)
                    try { assertTrue(decor.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                settle(270)
            }
            page.show(RequestScreen("session", ended = entries, remaining = 80_000))
            settle(0)
            checkGrid()
            checkNotNull(page.root.findViewById<View>(R.id.requests_ended)).performClick()
            assertTrue(search.requestFocus())
            settle(270)
            search.setText("media")
            settle(270)
            checkGrid()
            val list = checkNotNull(page.root.findViewById<RecyclerView>(R.id.requests_list))
            for (v in filters.drop(1) + filters.first()) {
                tap(v)
                assertTrue(v.isSelected)
                assertFalse(sort.isSelected)
                assertEquals(2, (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition())
            }
            tap(sort)
            assertTrue(sort.isSelected && filters.first().isSelected)
            checkGrid()
            assertEquals("media", search.text.toString())
            settle(0)
            checkGrid()
            assertTrue(checkNotNull(page.root.findViewById<View>(R.id.requests_record)).isShown)
            assertTrue(page.requests.tryReceive().isFailure)
        }
    }
}

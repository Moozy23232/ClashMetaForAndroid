package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.ObservedConnection
import com.github.kr328.clash.design.ObservedConnection.Route
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.RequestScreen
import com.github.kr328.clash.design.RequestsDesign
import java.util.Locale
import java.util.concurrent.TimeUnit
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
class RequestsDesignTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var page: RequestsDesign

    @After fun destroy() {
        page.dismiss()
        controller.pause().stop().destroy()
    }

    private fun entry(n: Int, route: Route): ObservedConnection {
        val dest = listOf("shop.example", "cdn.example", "api.example", "chat.example")[n % 4]
        val time = 1700000000000L - n * 20000
        val path = when (route) {
            Route.DIRECT -> listOf("DIRECT", "Domestic")
            Route.PROXY -> listOf("Tokyo 02", "Auto", "Media")
            Route.UNKNOWN -> listOf("REJECT")
        }
        return ObservedConnection("conn-$n", time, time + 13200, dest, "203.0.113.12", 443,
            if (n % 2 == 0) "TCP" else "UDP", "org.example.shop", 10112, "Sample Shop", null,
            "DomainSuffix", "example", path, route, 16384, 30120, 3072, 11003)
    }

    private val sample = RequestScreen(
        "a", listOf(entry(0, Route.DIRECT), entry(1, Route.PROXY), entry(2, Route.UNKNOWN), entry(3, Route.DIRECT)),
        listOf(entry(5, Route.PROXY)), 4,
    )
    private fun views(v: View = page.root): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)
    private fun texts() = views().filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun <T : View> find(id: Int): T = checkNotNull(page.root.findViewById(id))

    private fun flush(until: (() -> Boolean)? = null) {
        // ListAdapter computes its diff away from the UI thread. A burst of
        // successive swaps can take longer on a busy test host.
        repeat(if (until == null) 5 else 80) {
            shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
            if (until?.invoke() == true) return
            Thread.sleep(8)
        }
    }

    private fun open(width: Int, dark: Boolean, scale: Float, rtl: Boolean) {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        val ctx = ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
        page = RequestsDesign(ctx)
        page.root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        activity.setContentView(FrameLayout(activity).apply { addView(page.root, width, 820) })
        page.show(sample)
        flush()
    }

    @Test fun visibleRowsFilterSortAndSearchRealFieldsWithoutCallingService() {
        open(390, true, 1f, false)
        assertTrue(texts().any { it.contains("DIRECT") })
        assertTrue(texts().any { it.contains("Tokyo 02") })
        assertTrue(texts().any { it.contains("REJECT") })
        for ((id, expected) in listOf(
            R.id.requests_proxy to "cdn.example",
            R.id.requests_unknown to "api.example",
            R.id.requests_direct to "shop.example",
        )) {
            find<View>(id).performClick()
            flush()
            assertTrue(texts().contains(expected))
            if (id != R.id.requests_proxy) assertFalse(texts().contains("cdn.example"))
        }
        find<View>(R.id.requests_all).performClick()
        find<View>(R.id.requests_sort).performClick()
        flush()
        assertTrue(texts().indexOf("chat.example") < texts().indexOf("shop.example"))
        val input = find<EditText>(R.id.requests_search)
        input.setText("media")
        flush()
        assertTrue("cdn.example" in texts())
        assertFalse("shop.example" in texts())
        input.setText("ORG.EXAMPLE.SHOP")
        find<View>(R.id.requests_ended).performClick()
        flush()
        assertTrue("cdn.example" in texts())
        assertFalse("shop.example" in texts())
        assertTrue(page.requests.tryReceive().isFailure)
    }

    @Test fun recordingCountdownDoesNotResubmitUnchangedHistoryOrLoseFilters() {
        open(390, false, 1f, false)
        val root = find<RecyclerView>(R.id.requests_list)
        val screen = sample.copy(remaining = 120_000L)
        page.show(screen)
        find<View>(R.id.requests_ended).performClick()
        find<EditText>(R.id.requests_search).setText("example")
        flush()
        val adapter = root.adapter as androidx.recyclerview.widget.ListAdapter<*, *>
        val snapshot = adapter.currentList
        assertTrue("cdn.example" in texts())
        page.show(screen.copy(remaining = 119_000L, total = 9))
        flush()
        assertSame(snapshot, adapter.currentList)
        assertTrue(texts().any { it.contains("01:59") })
        assertTrue(texts().any { it == page.root.context.getString(R.string.requests_active, 9) })
        val updated = screen.copy(ended = listOf(entry(8, Route.DIRECT)))
        page.show(updated)
        flush()
        assertTrue("shop.example" in texts())
        assertFalse("cdn.example" in texts())
        page.show(updated.copy(error = R.string.requests_waiting))
        flush()
        assertFalse("shop.example" in texts())
        page.show(updated.copy(frozen = true, remaining = 0))
        flush()
        assertTrue("shop.example" in texts())
        assertTrue(page.root.context.getString(R.string.requests_frozen) in texts())
        find<View>(R.id.requests_proxy).performClick()
        flush()
        assertFalse("shop.example" in texts())
        page.show(RequestScreen("different", ended = updated.ended))
        flush()
        assertTrue(find<View>(R.id.requests_active).isSelected)
        assertTrue(page.requests.tryReceive().isFailure)
    }

    @Test fun onlyCountersAndTimeQualifyForStatsPayloads() {
        open(390, false, 1f, false)
        val row = entry(0, Route.DIRECT)
        assertTrue(row.sameMetadata(row.copy(seen = row.seen + 1, up = 0, down = 0,
            upRate = null, downRate = null)))
        for (changed in listOf(
            row.copy(id = "other"), row.copy(start = 0), row.copy(host = ""), row.copy(ip = ""),
            row.copy(port = 53), row.copy(network = "UDP"), row.copy(process = ""),
            row.copy(uid = 0), row.copy(app = ""), row.copy(rule = ""), row.copy(payload = ""),
            row.copy(icon = android.graphics.drawable.ColorDrawable(0xff123456.toInt()).constantState),
            row.copy(path = emptyList()), row.copy(route = Route.PROXY),
        )) assertFalse(row.sameMetadata(changed))
    }

    @Test fun elapsedClockHandlesCounterBoundsAndSortSurvivesRefresh() {
        open(390, false, 1f, false)
        val row = entry(0, Route.DIRECT)
        val sort = find<ImageView>(R.id.requests_sort)
        assertFalse(sort.isSelected)
        sort.performClick()
        for ((millis, expected) in listOf(-1L to "00:00", 59_999L to "00:59", 60_000L to "01:00",
            3_599_999L to "59:59", 3_600_000L to "1:00:00", 363_661_000L to "101:01:01")) {
            page.show(RequestScreen("a", active = listOf(row.copy(seen = row.start + millis)), total = 1))
            flush { expected in texts() }
            assertTrue("Expected $expected after $millis ms, saw ${texts()}", expected in texts())
            assertTrue(sort.isSelected)
            assertEquals(page.root.context.getString(R.string.requests_oldest), sort.contentDescription)
        }
        sort.performClick()
        assertFalse(sort.isSelected)
        assertEquals(page.root.context.getString(R.string.requests_newest), sort.contentDescription)
    }

    @Test fun liveHeadingsAreReusedOnlyForTheSameMinute() {
        open(390, true, 1f, false)
        val adapter = find<RecyclerView>(R.id.requests_list).adapter as androidx.recyclerview.widget.ListAdapter<*, *>
        fun heading(item: ObservedConnection): Any {
            page.show(RequestScreen("a", active = listOf(item), total = 1))
            flush()
            // Status, minute heading, connection.
            assertEquals(3, adapter.currentList.size)
            return checkNotNull(adapter.currentList[1])
        }
        val row = entry(0, Route.DIRECT)
        val original = heading(row)
        assertSame(original, heading(row.copy(seen = row.seen + 1000)))
        assertNotSame(original, heading(row.copy(start = row.start - 60_000)))
    }

    @Test fun elapsedOnlyUpdatesDoNotHideLaterRateOrTotalChanges() {
        open(390, false, 1f, false)
        val original = entry(0, Route.DIRECT)
        fun render(item: ObservedConnection, ready: (List<String>) -> Boolean) {
            page.show(RequestScreen("a", active = listOf(item), total = 1))
            // Wait for the asynchronous ListAdapter payload to reach the row.
            flush { ready(texts()) }
        }
        render(original) { fields -> fields.count { it.startsWith("↑") } == 1 }
        val first = texts().single { it.startsWith("↑") }
        val older = original.copy(seen = original.start + 63_000L)
        render(older) { "01:03" in it }
        assertTrue("01:03" in texts())
        assertTrue(first in texts())
        val rate = older.copy(upRate = 128L, downRate = 512L)
        render(rate) { fields -> fields.any { "128 B/s" in it } }
        val second = texts().single { it.startsWith("↑") }
        assertTrue("128 B/s" in second && "512 B/s" in second)
        assertFalse(first in texts())
        render(rate.copy(up = 2L, down = 5L)) { fields -> fields.any { "7 B" in it } }
        val third = texts().single { it.startsWith("↑") }
        assertTrue("7 B" in third && "128 B/s" in third)
        assertFalse(second in texts())
        render(rate.copy(upRate = null, downRate = null)) { fields -> fields.none { it.startsWith("↑") } }
        assertFalse(texts().any { it.startsWith("↑") })
    }

    @Test fun lateOwnerRebindsLabelAndIconWithoutPickingASharedPackage() {
        open(390, false, 1f, false)
        val row = entry(0, Route.DIRECT).copy(app = "", process = "org.example.shared")
        fun render(item: ObservedConnection) {
            page.show(RequestScreen("a", active = listOf(item), total = 1))
            flush()
        }
        render(row)
        assertTrue(texts().any { it.startsWith("UID 10112") })
        val mark = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE)
        render(row.copy(app = "Reader", process = "org.example.reader", icon = mark.constantState))
        assertTrue(texts().any { it.startsWith("Reader") })
        assertTrue(views().filterIsInstance<ImageView>().any {
            (it.drawable as? android.graphics.drawable.ColorDrawable)?.color == android.graphics.Color.BLUE
        })
        render(row.copy(uid = 0, process = ""))
        assertTrue(texts().any { it.startsWith(activity.getString(R.string.requests_incomplete)) })
        assertFalse(texts().any { it.startsWith("Reader") })
    }

    @Test fun detailsAndExplicitRecordingControls() {
        open(390, false, 1f, false)
        val list = find<RecyclerView>(R.id.requests_list)
        val row = (0 until list.childCount).map(list::getChildAt).first { it.isClickable }
        row.performClick()
        flush()
        val detail = ShadowDialog.getLatestDialog() as AlertDialog
        val text = views(detail.window!!.decorView).filterIsInstance<TextView>().joinToString { it.text }
        assertTrue(text.contains("Domestic → DIRECT") && text.contains("DomainSuffix"))
        assertTrue(text.contains("org.example.shop") && text.contains("203.0.113.12"))
        detail.dismiss()
        find<View>(R.id.requests_record).performClick()
        flush()
        assertTrue(page.requests.tryReceive().isFailure)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-1).performClick()
        flush()
        assertEquals(RequestsDesign.Action.Record, page.requests.tryReceive().getOrNull())
        page.show(sample.copy(remaining = 20000))
        find<View>(R.id.requests_record).performClick()
        assertEquals(RequestsDesign.Action.Stop, page.requests.tryReceive().getOrNull())
        find<View>(R.id.requests_clear).performClick()
        flush()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-1).performClick()
        flush()
        assertEquals(RequestsDesign.Action.Clear, page.requests.tryReceive().getOrNull())
        page.show(RequestScreen(error = R.string.requests_offline))
        flush()
        assertFalse(find<View>(R.id.requests_record).isEnabled)
        assertFalse("shop.example" in texts())
    }

    @Test fun rendersNarrowLargeTypeAndRtlWithoutCreatingAllHistoryRows() {
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1.3f)) {
            for (dark in listOf(true, false)) {
                val rtl = width == 720
                open(width, dark, scale, rtl)
                val search = find<EditText>(R.id.requests_search)
                assertTrue(search.height >= 48 && search.width > 180)
                assertTrue(find<View>(R.id.requests_record).width in 48 until width)
                val list = find<RecyclerView>(R.id.requests_list)
                assertTrue(list.height > 230 && list.childCount > 1)
                val image = Bitmap.createBitmap(width, 820, Bitmap.Config.ARGB_8888)
                page.root.draw(Canvas(image))
                image.recycle()
                page.show(sample.copy(frozen = true, ended = List(1024) { entry(it + 10, Route.PROXY) }))
                find<View>(R.id.requests_ended).performClick()
                // AsyncListDiffer may still be computing the 1024-row diff on a
                // busy test host. Wait for the submission, not a fixed 40 ms.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                do {
                    flush()
                } while (list.adapter!!.itemCount < 1024 && System.nanoTime() < deadline)
                assertTrue(list.childCount < 35)
                assertTrue(list.adapter!!.itemCount >= 1024)
            }
        }
    }

    @Test fun largeTypeWrapsTheRouteAndOwnerWithoutChangingTheDetails() {
        open(320, true, 2f, false)
        val row = entry(1, Route.PROXY).copy(app = "Audio Player 1",
            path = listOf("Example 04", "Auto", "Media"), upRate = 2048, downRate = 5012)
        fun render(item: ObservedConnection) {
            page.show(RequestScreen("a", active = listOf(item), total = 1))
            flush()
        }
        fun child(prefix: String) = views(find(R.id.requests_list)).filterIsInstance<TextView>()
            .single { it.text.startsWith(prefix) }

        render(row)
        val host = child(row.host)
        for (v in listOf(child("Example 04"), child("Audio Player 1"), child("↑"))) {
            assertTrue(v.width > host.width)
            val layout = v.layout
            for (i in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(i))
        }
        assertTrue(child("Example").text.endsWith("Media"))
        assertTrue(child("Audio").text.endsWith("UDP"))

        render(row.copy(app = "Audio Player 1 ".repeat(8), path = listOf("Example 04 ".repeat(8), "Media")))
        for (v in listOf(child("Audio"), child("Example"))) {
            assertEquals(2, v.lineCount)
            assertTrue(v.layout.getEllipsisCount(1) > 0)
        }
        render(row)
        assertTrue(child("Audio").text.endsWith("UDP"))
        assertEquals(0, child("Audio").layout.getEllipsisCount(0))
    }

    @Test fun rtlKeepsTheRouteWithItsIconAndNavigationAtTheLeadingEdge() {
        open(720, false, 1f, true)
        val back = find<ImageView>(R.id.requests_back)
        assertTrue(back.drawable.isAutoMirrored)
        val host = views().filterIsInstance<TextView>().first { it.text.toString() == "shop.example" }
        val title = views().filterIsInstance<TextView>().first {
            it.text.toString() == it.context.getString(R.string.requests_title)
        }
        val chain = views().filterIsInstance<TextView>().first { it.text.startsWith("DIRECT") }
        for (v in listOf(title, host, chain)) {
            assertTrue(v.layout.getLineRight(0) >= v.layout.width - 1)
        }
        assertEquals(View.TEXT_ALIGNMENT_CENTER, find<TextView>(R.id.requests_proxy).textAlignment)
        assertTrue(find<View>(R.id.requests_proxy).performClick())
        flush { "cdn.example" in texts() && "shop.example" !in texts() }
        assertTrue("cdn.example" in texts())
        assertFalse("shop.example" in texts())
    }

    @Test fun rtlSearchRestoresTheHintAndKeepsTheCaretVisibleInBothDirections() {
        open(320, true, 2f, true)
        val input = find<EditText>(R.id.requests_search)
        val clear = (input.parent as ViewGroup).getChildAt(1)
        fun tap(v: View) {
            val xy = IntArray(2)
            v.getLocationInWindow(xy)
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(now, now, action, xy[0] + v.width / 2f, xy[1] + v.height / 2f, 0)
                try { assertTrue(activity.window.decorView.dispatchTouchEvent(e)) } finally { e.recycle() }
            }
            flush()
        }
        tap(input)
        assertTrue(input.hasFocus())
        val frame = Bitmap.createBitmap(page.root.width, page.root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        for (query in listOf("org.example.long.process.".repeat(4), "تطبيق اختبار ".repeat(8))) {
            input.setText(query)
            for (i in listOf(query.length, 1, query.length / 2)) {
                input.setSelection(i)
                // EditText applies the viewport scroll during draw on older releases.
                repeat(4) {
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    page.root.draw(canvas)
                }
                val caret = input.layout.getPrimaryHorizontal(i) - input.scrollX
                val span = input.width - input.compoundPaddingLeft - input.compoundPaddingRight
                assertTrue("caret=$caret span=$span index=$i", caret in -1f..(span + 1f))
                assertEquals(1, input.lineCount)
                assertTrue(input.height >= 48)
            }
            tap(clear)
            flush { "shop.example" in texts() }
            assertTrue(input.text.isEmpty())
            assertEquals(0, input.scrollX)
            assertEquals(View.GONE, clear.visibility)
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, input.textAlignment)
            assertTrue(input.layout.width <= input.width)
            assertTrue(input.height >= 48)
            assertTrue("shop.example" in texts())
        }
        frame.recycle()
        assertTrue(page.requests.tryReceive().isFailure)
    }

    @Test fun emptyResultsFollowTheNoticeEvenAtDoubleTextSizeWithLittleRoom() {
        open(320, true, 2f, true)
        page.root.layoutParams = page.root.layoutParams.apply { height = 520 }
        val list = find<RecyclerView>(R.id.requests_list)
        val input = find<EditText>(R.id.requests_search)
        val ctx = page.root.context
        val message = ctx.getString(R.string.requests_no_match)
        input.setText("missing.example")
        flush { message in texts() && "shop.example" !in texts() }
        fun checkRows(notice: String, content: String) {
            val rows = views(list).filterIsInstance<TextView>()
            val first = rows.first { it.text.contains(notice) }
            val second = rows.first { it.text.toString() == content }
            assertTrue(first.bottom <= second.top)
            assertTrue("message ${second.top}..${second.bottom} of ${list.height} (${second.lineCount} lines)",
                second.top >= 0 && second.bottom <= list.height)
        }
        checkRows(ctx.getString(R.string.requests_tip), message)
        page.show(sample.copy(remaining = 91_000))
        flush()
        checkRows("01:31", message)
        page.show(sample.copy(error = R.string.requests_waiting))
        flush { ctx.getString(R.string.requests_waiting) in texts() }
        checkRows(ctx.getString(R.string.requests_tip), ctx.getString(R.string.requests_waiting))
        input.text.clear()
        page.show(sample)
        flush { "shop.example" in texts() }
        assertFalse(message in texts())
        page.show(RequestScreen(error = R.string.requests_offline))
        assertFalse(list.isShown)
        val offline = views().filterIsInstance<TextView>().single {
            it.isShown && it.text.toString() == ctx.getString(R.string.requests_offline)
        }
        flush()
        assertEquals((offline.parent as View).height, offline.height)
        assertTrue(page.requests.tryReceive().isFailure)
    }
}

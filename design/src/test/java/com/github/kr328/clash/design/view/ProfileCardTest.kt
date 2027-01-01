package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.ProfileAdapter
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.service.model.Profile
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
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h900dp-mdpi")
class ProfileCardTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val now = System.currentTimeMillis()
    private val data = List(6) { i ->
        Profile(UUID(0L, i.toLong()), listOf("Nord", "Home network", "Travel", "Studio", "Archive",
            "Very long subscription name with several words")[i], when (i) {
            2, 4 -> Profile.Type.File
            3 -> Profile.Type.External
            else -> Profile.Type.Url
        }, "private-source", i == 0, 0L, 0L, when (i) { 0 -> 8L shl 30; 1 -> 7L shl 30; else -> 0L },
            if (i < 2) 200L shl 30 else 0L, if (i == 0 || i == 5) now + 864000000L else 0L,
            now - 3600000L * (i + 1), i != 4, i == 4)
    }

    @After fun destroy() { controller.pause().stop().destroy() }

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
        activity.setContentView(FrameLayout(activity).apply { addView(view, width, 720) })
        flush()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, 720)
    }

    private fun children(view: View): List<View> = if (view is ViewGroup)
        listOf(view) + (0 until view.childCount).flatMap { children(view.getChildAt(it)) } else listOf(view)

    @Test fun presentationOrderSurvivesRefreshAndNeverRestoresADeletedProfile() {
        val fresh = data[3].copy(name = "Renamed")
        val current = data.dropLast(1).map { if (it.uuid == fresh.uuid) fresh else it }
        val sorted = current.inDisplayOrder("bad,${data[3].uuid},${data[0].uuid},${data[5].uuid},${data[3].uuid}")
        assertEquals(listOf(fresh, data[0], data[1], data[2], data[4]), sorted)
        assertSame(fresh, sorted.first())
        assertEquals(current, current.inDisplayOrder(""))
    }

    @Test fun cardSelectionMenuMetadataAndEmptyStateAcrossWindows() {
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                val ctx = context(scale, dark)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_profiles, null)
                fun child(id: Int) = checkNotNull(root.findViewById<View>(id))
                child(R.id.activity_bar_close_view).visibility = View.GONE
                (child(R.id.activity_bar_title_view) as TextView).apply {
                    text = ctx.getString(R.string.profiles)
                    setPaddingRelative(20, 0, 0, 0)
                }
                val list = children(root).filterIsInstance<RecyclerView>().single()
                val chosen = mutableListOf<Profile>()
                val menu = mutableListOf<Profile>()
                val adapter = ProfileAdapter({ chosen += it }, { menu += it })
                val columns = ctx.profileColumns(width - 20)
                assertEquals(if (width == 720) 2 else 1, columns)
                list.layoutManager = GridLayoutManager(ctx, columns)
                list.setPadding(10, 56, 10, 0)
                list.adapter = adapter
                adapter.submitList(data)
                val actions = listOf(R.id.add_view, R.id.sort_view, R.id.update_view).map { child(it) }
                actions.forEach { it.visibility = View.VISIBLE }
                show(root, width, rtl)
                assertTrue(actions.all { it.width >= 48 && it.height >= 48 })
                val card = list.findViewHolderForAdapterPosition(0)!!.itemView as ProfileCard
                assertTrue(card.isSelected)
                assertTrue(children(card).filterIsInstance<TextView>().any { it.text == "Nord" && it.width >= 36 })
                assertTrue(children(card).none { it.contentDescription?.contains("private-source") == true })
                val usage = children(card).filterIsInstance<UsageBarView>().single()
                assertEquals(40, usage.usageProgress)
                val other = list.findViewHolderForAdapterPosition(1)!!.itemView as ProfileCard
                val second = children(other).filterIsInstance<UsageBarView>().single()
                assertFalse(other.isSelected)
                assertEquals(35, second.usageProgress)
                for ((row, bar) in listOf(card to usage, other to second)) {
                    assertSame(row, bar.parent)
                    assertEquals(16, bar.left)
                    assertEquals(row.width - 16, bar.right)
                    assertEquals(row.height - 12, bar.bottom)
                }
                assertEquals(usage.width, second.width)
                if (columns > 1) assertEquals(card.top + usage.bottom, other.top + second.bottom)
                val action = children(card).filterIsInstance<ImageButton>().single()
                assertEquals(48, action.width)
                assertTrue(card.performClick())
                assertTrue(action.performClick())
                assertTrue(card.performLongClick())
                assertEquals(listOf(data[0]), chosen)
                assertEquals(listOf(data[0], data[0]), menu)
                val bitmap = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
                if (dir != null && dark && ((width == 390 && !rtl) || (width == 720 && rtl) || (width == 320 && !rtl))) {
                    val name = when {
                        width == 320 -> "profiles_large_ltr.png"
                        rtl -> "profiles_dark_rtl.png"
                        else -> "profiles_dark_ltr.png"
                    }
                    java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                }
                bitmap.recycle()
                card.bind(data[2].copy(total = 2, download = Long.MAX_VALUE, upload = 4), {}, {})
                assertFalse(card.isSelected)
                assertEquals(View.GONE, usage.visibility)
                list.visibility = View.GONE
                child(R.id.empty_view).visibility = View.VISIBLE
                actions.forEach { it.visibility = View.GONE }
                flush()
                assertTrue(children(root).filterIsInstance<TextView>().any {
                    it.isShown && it.text == ctx.getString(R.string.new_profile) && it.height >= 48
                })
            }
        }
    }

    @Test fun selectionPayloadUpdatesActionsButMixedChangesStillBindAllFields() {
        val ctx = context(1f, false)
        val chosen = mutableListOf<Profile>()
        val menu = mutableListOf<Profile>()
        val adapter = ProfileAdapter({ chosen += it }, { menu += it })
        val list = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 1)
            itemAnimator = null
            this.adapter = adapter
        }
        val payloads = mutableListOf<Any?>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                repeat(itemCount) { payloads.add(payload) }
            }
        })
        fun submit(items: List<Profile>) {
            var committed = false
            adapter.submitList(items) { committed = true }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!committed && System.nanoTime() < deadline) {
                Thread.sleep(2)
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertTrue(committed)
            flush()
        }
        submit(data)
        show(list, 390)
        fun row(i: Int) = list.findViewHolderForAdapterPosition(i)!!.itemView as ProfileCard
        val first = row(0)
        val second = row(1)
        val switched = data.mapIndexed { i, p -> p.copy(active = i == 1) }
        submit(switched)
        assertEquals(2, payloads.size)
        assertTrue(payloads.all { it != null })
        assertSame(first, row(0))
        assertSame(second, row(1))
        assertFalse(first.isSelected)
        assertTrue(second.isSelected)
        first.performClick()
        second.performLongClick()
        children(first).filterIsInstance<ImageButton>().single().performClick()
        assertEquals(listOf(switched[0]), chosen)
        assertEquals(listOf(switched[1], switched[0]), menu)

        payloads.clear()
        val edited = switched.toMutableList()
        edited[1] = edited[1].copy(active = false, name = "Changed", download = 16L shl 30)
        submit(edited)
        assertEquals(listOf<Any?>(null), payloads)
        assertFalse(row(1).isSelected)
        assertTrue(children(row(1)).filterIsInstance<TextView>().any { it.text == "Changed" })
        assertEquals(80, children(row(1)).filterIsInstance<UsageBarView>().single().usageProgress)
        row(1).performClick()
        assertEquals(edited[1], chosen.last())
    }

    @Test fun elapsedOnlyTouchesAttachedCardsAndRechecksBoundariesOnReturn() {
        val ctx = context(1f, false)
        val adapter = ProfileAdapter({}, {})
        val list = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 1)
            this.adapter = adapter
        }
        var changes = 0
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changes += itemCount
            }
        })
        val item = data[0].copy(updatedAt = now - TimeUnit.HOURS.toMillis(49),
            expire = now + TimeUnit.MINUTES.toMillis(10))
        adapter.submitList(listOf(item))
        show(list, 620)
        val holder = list.findViewHolderForAdapterPosition(0) as ProfileAdapter.Holder
        fun age(days: Int) = ctx.resources.getQuantityString(R.plurals.profiles_age_days, days, days)
        val fields = children(holder.card).filterIsInstance<TextView>()
        val elapsed = fields.single { it.text == age(2) }
        val expiry = fields.single { it.background is android.graphics.drawable.GradientDrawable }
        val current = expiry.currentTextColor
        adapter.updateElapsed(list, now + TimeUnit.HOURS.toMillis(1))
        assertEquals(age(2), elapsed.text.toString())
        assertNotEquals(current, expiry.currentTextColor)
        adapter.updateElapsed(list, now + TimeUnit.DAYS.toMillis(1))
        assertEquals(age(3), elapsed.text.toString())
        // Simulate a cached holder coming back with no full bind and the original wall clock.
        adapter.onViewAttachedToWindow(holder)
        assertEquals(age(2), elapsed.text.toString())
        assertEquals(current, expiry.currentTextColor)
        assertEquals(0, changes)
    }

    @Test fun proportionalTrackHasNoGapWaveOrTrailingDot() {
        for (dark in listOf(true, false)) for (rtl in listOf(true, false)) {
            val ctx = context(1f, dark)
            val bar = UsageBarView(ctx)
            val width = 400
            show(bar, width, rtl)
            bar.layout(0, 0, width, 12)
            val pixels = Bitmap.createBitmap(width, 12, Bitmap.Config.ARGB_8888)
            fun color(x: Int, y: Int) = pixels.getPixel(if (rtl) width - 1 - x else x, y)
            for (level in listOf(-1, 0, 35, 40, 500, 900, 1000, 2000)) {
                bar.usageProgress = level
                pixels.eraseColor(0)
                bar.draw(Canvas(pixels))
                val expected = level.coerceIn(0, 1000)
                assertEquals(expected, bar.usageProgress)
                val fill = width * expected / 1000
                val tint = ctx.resolveThemedColor(if (expected >= 900) R.attr.dashDelayWarn else R.attr.dashAccent)
                val remaining = color(width - 4, 6)
                if (expected != 1000) assertNotEquals(tint, remaining)
                for (x in 2 until width - 2) {
                    assertEquals(0, color(x, 2))
                    assertEquals(0, color(x, 9))
                    assertEquals(255, android.graphics.Color.alpha(color(x, 6)))
                    if (x < fill - 2) assertEquals(tint, color(x, 6))
                    if (x >= fill) assertEquals(remaining, color(x, 6))
                }
                assertTrue(kotlin.math.abs((0 until width).count { color(it, 6) == tint } - fill) <= 2)
            }
            pixels.recycle()
        }
    }

    @Test fun logCaptureAndHistoryShareInsetsWithSpaceBeforeTheDivider() {
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1f)) {
            for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
                val ctx = context(scale, dark)
                val root = LayoutInflater.from(ctx).inflate(R.layout.design_logs, null)
                val title = checkNotNull(root.findViewById<TextView>(R.id.activity_bar_title_view))
                title.setText(R.string.logs)
                val start = children(root).filterIsInstance<ActionLabel>().single()
                val list = checkNotNull(root.findViewById<RecyclerView>(R.id.recycler_list))
                val content = start.parent as ViewGroup
                val divider = content.getChildAt(content.indexOfChild(start) + 1)
                val history = content.getChildAt(content.indexOfChild(start) + 2) as TextView
                var taps = 0
                start.setOnClickListener { taps++ }
                show(root, width, rtl)
                assertEquals(16, divider.top - start.bottom)
                assertEquals(start.left, history.left + history.paddingLeft)
                assertEquals(start.right, history.right - history.paddingRight)
                assertEquals(start.left, list.left)
                assertEquals(start.right, list.right)
                assertEquals(start.left, divider.left)
                assertEquals(start.right, divider.right)
                assertTrue(start.height >= 64)
                assertTrue(start.getChildAt(0).performClick())
                assertEquals(1, taps)
                val capture = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(capture))
                capture.recycle()
            }
        }
    }

    @Test fun dragThenKeyboardMoveAndSaveOrCancel() {
        val ctx = context(1f, true)
        var saved: List<UUID>? = null
        var closed = false
        fun open() = ProfileOrderSheet(ctx, data, { closed = true }, { saved = it }).also { show(it, 390) }
        val first = open()
        fun button(sheet: View, label: String) =
            children(sheet).filterIsInstance<ImageButton>().single { it.contentDescription == label }
        button(first, ctx.getString(R.string.profiles_later, "Nord")).performClick()
        flush()
        button(first, ctx.getString(R.string.close)).performClick()
        assertTrue(closed)
        assertNull(saved)
        val second = open()
        val list = children(second).filterIsInstance<RecyclerView>().single()
        val row = list.getChildAt(0) as ViewGroup
        val handle = row.getChildAt(row.childCount - 1)
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                row.left + handle.left + handle.width / 2f, y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        }
        val y = row.height / 2f
        send(MotionEvent.ACTION_DOWN, y)
        for (step in 1..7) send(MotionEvent.ACTION_MOVE, y + step * 10)
        send(MotionEvent.ACTION_UP, y + 70)
        flush()
        assertEquals(1, list.getChildAdapterPosition(row))
        button(second, ctx.getString(R.string.profiles_later, "Nord")).performClick()
        flush()
        button(second, ctx.getString(R.string.save)).performClick()
        assertEquals(listOf(1, 2, 0, 3, 4, 5).map { data[it].uuid }, saved)
    }
}

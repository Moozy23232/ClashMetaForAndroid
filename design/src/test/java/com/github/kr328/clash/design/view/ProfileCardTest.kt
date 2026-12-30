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
        }, "private-source", i == 0, 0L, 0L, if (i == 0) 16L shl 30 else 0L,
            if (i == 0) 50L shl 30 else 0L, if (i == 0 || i == 5) now + 864000000L else 0L,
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
                val usage = children(card).filterIsInstance<WavyUsageView>().single()
                assertEquals(320, usage.usageProgress)
                val action = children(card).filterIsInstance<ImageButton>().single()
                assertEquals(48, action.width)
                assertTrue(card.performClick())
                assertTrue(action.performClick())
                assertTrue(card.performLongClick())
                assertEquals(listOf(data[0]), chosen)
                assertEquals(listOf(data[0], data[0]), menu)
                val bitmap = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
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

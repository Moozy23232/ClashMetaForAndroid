package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.LogcatDesign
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
import java.util.Date
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
class LogcatDesignTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var screen: LogcatDesign
    private val root get() = screen.root
    private val list get() = root.child<RecyclerView>(R.id.recycler_list)
    private fun <T : View> View.child(id: Int) = checkNotNull(findViewById<T>(id))

    @After fun close() {
        if (::screen.isInitialized) screen.cancel()
        controller.pause().stop().destroy()
    }

    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)

    private fun open(live: Boolean) {
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(R.style.AppThemeDark)
        activity.setTitle(R.string.logcat)
        screen = LogcatDesign(activity, live)
        activity.setContentView(root)
        flush()
    }

    private fun sample(i: Int) = LogMessage(
        LogMessage.Level.values()[i % LogMessage.Level.values().size],
        "Entry $i", Date(i * 1000L)
    )

    private fun row(index: Int) = checkNotNull(list.findViewHolderForAdapterPosition(index)).itemView

    @Test fun newestFollowsAtTopAndReadingOlderMessagesKeepsTheirVisualPosition() {
        open(true)
        val events = mutableListOf<String>()
        list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = fail("Unexpected full invalidation")
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                events.add("add $positionStart $itemCount")
            }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                events.add("remove $positionStart $itemCount")
            }
        })
        screen.patchMessages(List(128, ::sample), 0)
        flush()
        assertEquals("Entry 127", row(127).child<TextView>(R.id.message_view).text.toString())
        screen.patchMessages(listOf(sample(128)), 1)
        flush()
        assertEquals("Entry 128", row(127).child<TextView>(R.id.message_view).text.toString())
        assertEquals(listOf("add 0 128", "remove 0 1", "add 127 1"), events)
        assertTrue(list.childCount in 1..20)

        list.scrollBy(0, 950)
        flush()
        assertTrue(list.canScrollVertically(-1))
        val index = (list.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
        assertTrue(index in 5..125)
        val anchor = row(index)
        val top = anchor.top
        val text = anchor.child<TextView>(R.id.message_view).text.toString()
        screen.patchMessages(List(5) { sample(129 + it) }, 5)
        flush()
        assertSame(anchor, row(index - 5))
        assertEquals(top, anchor.top)
        assertEquals(text, anchor.child<TextView>(R.id.message_view).text.toString())
        assertEquals(listOf("remove 0 5", "add 123 5"), events.takeLast(2))

        // On resume the entire previous window may have expired.
        screen.patchMessages(List(128) { sample(400 + it) }, 128)
        flush()
        assertEquals(128, list.adapter!!.itemCount)
        assertEquals(listOf("remove 0 128", "add 0 128"), events.takeLast(2))
        val actions = root.child<ViewGroup>(R.id.action_layout)
        actions.getChildAt(1).performClick()
        assertEquals(LogcatDesign.Request.Close, screen.requests.tryReceive().getOrThrow())
    }

    @Test fun fileStaysChronologicalAndLongPressCopiesTheRecycledMessage() {
        open(false)
        screen.patchMessages(List(1500, ::sample), 0)
        flush()
        assertEquals(1500, list.adapter!!.itemCount)
        assertEquals("Entry 0", row(0).child<TextView>(R.id.message_view).text.toString())
        assertTrue(list.childCount in 1..20)
        val neutral = row(0).child<TextView>(R.id.level_view).currentTextColor
        val warning = row(2).child<TextView>(R.id.level_view).currentTextColor
        val error = row(3).child<TextView>(R.id.level_view).currentTextColor
        assertEquals(3, setOf(neutral, warning, error).size)
        val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
        if (dir != null) {
            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 390, 844)
            val bmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bmp))
            java.io.FileOutputStream(java.io.File(dir, "logcat_dark.png")).use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
            val rtlScreen = LogcatDesign(activity, false)
            try {
                rtlScreen.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
                activity.setContentView(rtlScreen.root)
                rtlScreen.patchMessages(List(25, ::sample), 0)
                flush()
                rtlScreen.root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
                rtlScreen.root.layout(0, 0, 390, 844)
                val rtlBmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
                rtlScreen.root.draw(android.graphics.Canvas(rtlBmp))
                java.io.FileOutputStream(java.io.File(dir, "logcat_dark_rtl.png")).use { out ->
                    rtlBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                rtlBmp.recycle()
            } finally {
                rtlScreen.cancel()
                activity.setContentView(root)
                flush()
            }
        }
        list.scrollToPosition(1200)
        flush()
        val message = row(1200)
        assertEquals(neutral, message.child<TextView>(R.id.level_view).currentTextColor)
        assertTrue(message.performLongClick())
        flush()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("Entry 1200", clipboard.primaryClip!!.getItemAt(0).text.toString())

        val actions = root.child<ViewGroup>(R.id.action_layout).getChildAt(0) as ViewGroup
        actions.getChildAt(1).performClick()
        assertEquals(LogcatDesign.Request.Export, screen.requests.tryReceive().getOrThrow())
        actions.getChildAt(0).performClick()
        assertEquals(LogcatDesign.Request.Delete, screen.requests.tryReceive().getOrThrow())
    }
}

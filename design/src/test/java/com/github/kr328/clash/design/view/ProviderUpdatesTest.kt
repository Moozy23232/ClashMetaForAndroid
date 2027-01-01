package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Provider
import com.github.kr328.clash.design.ProvidersDesign
import com.github.kr328.clash.design.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
class ProviderUpdatesTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var screen: ProvidersDesign
    private val root get() = screen.root
    private val list get() = all(root).filterIsInstance<RecyclerView>().single()
    private val providers = List(300) { i ->
        val source = when (i % 7) {
            1 -> Provider.VehicleType.Inline
            2, 4 -> Provider.VehicleType.File
            else -> Provider.VehicleType.HTTP
        }
        val type = if (i < 3) Provider.Type.Proxy else Provider.Type.Rule
        Provider("Resource $i", type, source, if (i == 2) -6795364578871L else System.currentTimeMillis() - 3600000L)
    }

    @After fun close() {
        if (::screen.isInitialized) screen.cancel()
        controller.pause().stop().destroy()
    }

    private fun all(v: View): List<View> = if (v is ViewGroup)
        listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
    private fun <T : View> View.child(id: Int) = checkNotNull(findViewById<T>(id))

    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

    private fun open(items: List<Provider> = providers) {
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(R.style.AppThemeDark)
        activity.setTitle(R.string.providers)
        screen = ProvidersDesign(activity, items)
        activity.setContentView(root)
        flush()
    }

    private fun row(index: Int) = checkNotNull(list.findViewHolderForAdapterPosition(index)).itemView
    private fun next() = screen.requests.tryReceive().getOrThrow() as ProvidersDesign.Request.Update

    private fun bulk() {
        root.child<View>(R.id.activity_bar_layout).child<View>(R.id.update_view).performClick()
    }

    @Test fun bulkKeepsOriginalIndicesAndNeverStartsInlineOrBusyRows() {
        open()
        assertEquals(300, list.adapter!!.itemCount)
        assertTrue(list.childCount in 1..20)
        val first = row(0).child<View>(R.id.end_view)
        assertTrue(first.performClick())
        assertEquals(0, next().index)
        assertFalse(first.isEnabled)
        val dir = System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { mkdirs() } }
        if (dir != null) {
            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 390, 844)
            val bmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bmp))
            java.io.FileOutputStream(java.io.File(dir, "providers_dark.png")).use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
            val rtlScreen = ProvidersDesign(activity, providers.take(15))
            try {
                rtlScreen.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
                activity.setContentView(rtlScreen.root)
                flush()
                rtlScreen.root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
                rtlScreen.root.layout(0, 0, 390, 844)
                val rtlBmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
                rtlScreen.root.draw(android.graphics.Canvas(rtlBmp))
                java.io.FileOutputStream(java.io.File(dir, "providers_dark_rtl.png")).use { out ->
                    rtlBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                rtlBmp.recycle()
            } finally {
                rtlScreen.cancel()
                activity.setContentView(root)
                flush()
            }
        }
        first.performClick()
        assertEquals(View.GONE, row(1).child<View>(R.id.end_view).visibility)
        row(1).child<View>(R.id.end_view).performClick()
        assertTrue(screen.requests.tryReceive().isFailure)
        bulk()
        bulk()
        for ((i, provider) in providers.withIndex()) {
            if (i == 0 || provider.vehicleType == Provider.VehicleType.Inline) continue
            assertEquals(ProvidersDesign.Request.Update(i, provider), next())
        }
        assertTrue(screen.requests.tryReceive().isFailure)

        // Resolve a later item first. The other update must stay busy until its own result.
        screen.launch { screen.notifyUpdated(2) }
        flush()
        assertFalse(first.isEnabled)
        assertTrue(row(2).child<View>(R.id.end_view).isEnabled)
        bulk()
        assertEquals(2, next().index)
        assertTrue(screen.requests.tryReceive().isFailure)
    }

    @Test fun completionUpdatesOnlyProgressAndElapsedTextAndAllowsRetry() {
        open()
        val label = row(2).child<TextView>(R.id.title_view)
        val age = row(2).child<TextView>(R.id.summary_view)
        val button = row(2).child<View>(R.id.end_view)
        val busy = row(2).child<View>(R.id.progress_view)
        var refreshes = 0
        list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                if (payload == null) refreshes += itemCount
            }
        })
        var writes = 0
        label.doAfterTextChanged { writes++ }
        assertTrue(age.text.contains("—"))
        assertTrue(button.contentDescription.contains(providers[2].name))
        assertTrue(button.width >= 48 && button.height >= 48)
        repeat(8) {
            assertTrue(button.performClick())
            assertEquals(2, next().index)
            assertEquals(View.VISIBLE, busy.visibility)
            screen.launch { screen.notifyUpdated(2) }
            flush()
            assertTrue(age.text.contains("—"))
            assertEquals(View.GONE, busy.visibility)
            assertTrue(button.isEnabled)
        }
        button.performClick()
        screen.launch { screen.notifyChanged(next().index) }
        flush()
        screen.updateElapsed()
        assertTrue(age.text.contains(activity.getString(R.string.recently)))
        assertEquals(0, writes)
        assertEquals(0, refreshes)
        assertSame(label, row(2).child<TextView>(R.id.title_view))
    }

    @Test fun detachedRowsResyncWhileInlineAndEmptyListsStayInert() {
        open()
        row(0).child<View>(R.id.end_view).performClick()
        assertEquals(0, next().index)
        list.scrollToPosition(150)
        flush()
        assertNull(list.findViewHolderForAdapterPosition(0))
        screen.launch { screen.notifyChanged(0) }
        flush()
        list.scrollToPosition(0)
        flush()
        assertTrue(row(0).child<View>(R.id.end_view).isEnabled)
        assertEquals(View.GONE, row(0).child<View>(R.id.progress_view).visibility)
        assertTrue(row(0).child<TextView>(R.id.summary_view).text.contains(activity.getString(R.string.recently)))
        assertEquals(View.GONE, row(1).child<View>(R.id.end_view).visibility)
        assertEquals(View.VISIBLE, row(2).child<View>(R.id.end_view).visibility)
        screen.cancel()
        open(emptyList())
        bulk()
        assertEquals(0, list.adapter!!.itemCount)
        assertTrue(screen.requests.tryReceive().isFailure)
    }
}

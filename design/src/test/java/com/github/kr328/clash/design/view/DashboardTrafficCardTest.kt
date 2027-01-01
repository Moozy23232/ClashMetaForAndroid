package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardTrafficCardTest {
    private fun all(view: View): List<View> = if (view is ViewGroup)
        listOf(view) + (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else listOf(view)

    @Test fun roundedCountersDoNotRewriteTheMetricAndResetStillReachesBothCards() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        activity.setTheme(R.style.AppThemeLight)
        val store = UiStore(activity)
        val saved = store.dashboardLayout
        store.dashboardLayout = DashboardLayout(listOf(
            DashboardWidget.Speed, DashboardWidget.Traffic, DashboardWidget.Status
        )).encode()
        val page = MainDesign(activity)
        val root = page.root
        activity.setContentView(root)
        fun sample(upload: Long, download: Long) {
            // Both words use the byte form of the wire representation.
            val packed = (upload shl 32) or download
            val job = page.launch { page.setTraffic(packed, packed) }
            shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.MILLISECONDS)
            assertTrue(job.isCompleted && !job.isCancelled)
        }
        try {
            sample(4096, 8192)
            val metric = all(root).filterIsInstance<DashboardMetric>().single()
            val speed = checkNotNull(root.findViewById<DashboardSpeedCard>(R.id.speed_card))
            val texts = all(metric).filterIsInstance<TextView>()
            val summary = checkNotNull(speed.findViewById<TextView>(R.id.speed_summary))
            fun verify(total: String, up: String, down: String) {
                assertEquals(activity.getString(R.string.format_traffic_forwarded, total), summary.text.toString())
                assertEquals(total, texts[1].text.toString())
                assertEquals(activity.getString(R.string.widget_traffic_count, up, down), texts[2].text.toString())
            }
            verify("12 KiB", "4 KiB", "8 KiB")
            if (android.os.Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.takeIf { it.isNotBlank() }?.let { dir ->
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 390, 844)
                val bmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                val tv = android.util.TypedValue()
                if (activity.theme.resolveAttribute(R.attr.dashBackground, tv, true)) canvas.drawColor(tv.data)
                root.draw(canvas)
                java.io.File(dir).apply { mkdirs() }
                    .resolve("dashboard_traffic_light_ltr.png")
                    .outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            var writes = 0
            texts.forEach { it.doAfterTextChanged { writes++ } }
            for (offset in 1..4) sample(4096L + offset, 8192)
            assertEquals(0, writes)
            sample(5120, 8192)
            verify("13 KiB", "5 KiB", "8 KiB")
            assertTrue(writes > 0)
            sample(5120, 512)
            verify("5.5 KiB", "5 KiB", "512 B")
            sample(0, 0)
            verify("0 B", "0 B", "0 B")
        } finally {
            page.cancel()
            store.dashboardLayout = saved
            host.pause().stop().destroy()
        }
    }
}

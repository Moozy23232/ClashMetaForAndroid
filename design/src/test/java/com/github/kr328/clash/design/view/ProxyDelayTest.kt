package com.github.kr328.clash.design.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.DelayTests
import com.github.kr328.clash.design.model.ProxyState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w390dp-h840dp-mdpi")
class ProxyDelayTest {
    private fun context(dark: Boolean): Context {
        val base = RuntimeEnvironment.getApplication()
        base.applicationInfo.flags = base.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        return ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
    }

    @Test fun resultsAreDistinctAndTheWarningRemainsTappable() {
        for (dark in listOf(true, false)) for (rtl in listOf(false, true)) {
            val ctx = context(dark)
            val config = ProxyViewConfig(ctx, 2)
            val view = ProxyView(ctx, config)
            view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            var checks = 0
            var selects = 0
            view.onDelayClick = { checks++ }
            view.setOnClickListener { selects++ }
            val parent = ProxyState("")
            fun render(value: Int, pending: Boolean = false): Bitmap {
                val state = ProxyViewState(config, Proxy("Demo", "Demo", "AnyTLS", "AnyTLS", value, false), parent, null)
                state.testing = pending
                state.update(true)
                view.state = state
                view.measure(View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY), 0)
                view.layout(0, 0, 180, view.measuredHeight)
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                assertTrue(view.createAccessibilityNodeInfo()?.contentDescription?.toString().orEmpty().contains(state.delayDescription))
                return image
            }
            val untested = render(0)
            assertTrue(view.state!!.untested)
            val pending = render(65535, true)
            assertEquals("…", view.state!!.delayText)
            val measured = render(42)
            assertEquals("42 ms", view.state!!.delayText)
            render(65534).recycle()
            assertEquals("65534 ms", view.state!!.delayText)
            val failed = render(65535)
            assertEquals("!", view.state!!.delayText)
            val states = listOf(untested, pending, measured, failed)
            states.forEachIndexed { i, bitmap ->
                for (j in 0 until i) assertFalse(bitmap.sameAs(states[j]))
            }
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 10, action, if (rtl) 22f else 158f, view.height - 22f, 0)
                try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals("RTL = $rtl, direction = ${view.layoutDirection}", 1, checks)
            assertEquals(0, selects)
            view.performAccessibilityAction(R.id.url_test_view, null)
            assertEquals(2, checks)
            states.forEach { it.recycle() }
        }
    }

    @Test fun reloadingDoesNotCompleteACheckAndCancellationDoesNotInventFailure() = runBlocking {
        val events = mutableListOf<Int>()
        val pending = DelayTests { events += it }
        val done = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            pending.run(0, "A") { done.await() }
        }
        pending.run(0, "A") { fail("duplicate") }
        pending.run(0, null) { fail("overlap") }
        assertTrue(pending.testing(0, "A"))
        assertFalse(pending.testing(1, "A"))
        assertFalse(pending.testing(0, "B"))
        pending.run(1, null) {
            assertTrue(pending.testing(1, "A") && pending.testing(1, "B"))
            pending.run(1, "A") { fail("group in flight") }
        }
        assertTrue(pending.testing(0, "A"))
        done.complete(Unit)
        first.join()
        assertFalse(pending.testing(0, "A"))
        assertEquals(listOf(0, 1, 1, 0), events)
        val stale = launch(start = CoroutineStart.UNDISPATCHED) {
            pending.run(0, null) { awaitCancellation() }
        }
        pending.cancel()
        assertFalse(pending.testing(0, "A"))
        pending.run(0, "A") {
            stale.join()
            assertTrue(pending.testing(0, "A"))
        }
        assertTrue(stale.isCancelled)
        assertFalse(pending.testing(0, "A"))
    }
}

package com.github.kr328.clash.util

import android.app.Activity
import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.StatusClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 31, 35], qualifiers = "w400dp-h900dp-mdpi")
class DashboardExitTest {
    private lateinit var page: MainDesign

    private fun find(view: View, predicate: (View) -> Boolean): View? {
        if (predicate(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            find(view.getChildAt(i), predicate)?.let { return it }
        }
        return null
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idleFor(32L, java.util.concurrent.TimeUnit.MILLISECONDS)
        repeat(3) {
            page.root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            page.root.layout(0, 0, 400, 900)
        }
    }

    private fun tap(id: Int) {
        assertTrue(page.root.findViewById<View>(id)!!.performClick())
        layout()
    }

    private fun showExit(value: Boolean) {
        tap(R.id.widget_edit)
        // Entering edit mode can move keyboard focus to a lower visible row.
        page.root.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.dashboard_list)!!.scrollToPosition(0)
        layout()
        val title = page.context.getString(R.string.widget_settings)
        checkNotNull(find(page.root) { it.contentDescription == title }).performClick()
        layout()
        val alert = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        val label = page.context.getString(R.string.widget_exit)
        val toggle = find(alert.window!!.decorView) { it is Switch && it.text == label } as Switch
        assertEquals(!value, toggle.isChecked)
        toggle.performClick()
        alert.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        layout()
        assertEquals(if (value) View.VISIBLE else View.GONE,
            page.root.findViewById<View>(R.id.exit_controls)!!.visibility)
    }

    @Test fun firstUseShowsAnOptOutBeforeOneAutomaticCheckAndReusesTheSameRoute() = runTest {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        activity.setTheme(R.style.AppThemeLight)
        page = MainDesign(activity)
        activity.setContentView(page.root)
        layout()
        var calls = 0
        val store = UiStore(activity)
        assertTrue(store.automaticExitCheck)
        assertTrue(store.needsExitNotice)
        val controller = ExitIpController(this, page, store, StatusClient(activity), lookup = {
            calls++
            ExitIpController.Observation(ExitSource.SYSTEM, ExitIpProbe.Result(
                "203.0.113.7", "JP", "Example", ExitIpProbe.Type.UNKNOWN, null))
        }, identify = { ExitRoute(10, null, 0) }, memory = ExitRefresh.Memory()) { false }
        fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        controller.setForeground(true)
        idle(450)
        val notice = activity.getString(R.string.exit_probe_first_notice)
        assertNotNull(find(activity.window.decorView) { it is TextView && it.text == notice })
        controller.refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(0, calls)
        controller.setForeground(false)
        idle(7000)
        advanceUntilIdle()
        assertEquals(0, calls)
        assertTrue(store.needsExitNotice)
        controller.setForeground(true)
        idle(7000)
        advanceUntilIdle()
        assertEquals(1, calls)
        assertFalse(UiStore(activity).needsExitNotice)
        controller.setForeground(false)
        controller.setForeground(true)
        advanceUntilIdle()
        assertTrue(controller.refresh.restored)
        assertEquals(1, calls)
        controller.setForeground(false)
        host.pause().stop().destroy()
    }

    @Test fun explicitOptOutPersistsAndCannotBeOverriddenByRouteEvents() = runTest {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        activity.setTheme(R.style.AppThemeLight)
        page = MainDesign(activity)
        activity.setContentView(page.root)
        layout()
        var calls = 0
        var localReads = 0
        fun create() = ExitIpController(this, page, UiStore(activity), StatusClient(activity),
            lookup = { calls++; null }, identify = { localReads++; ExitRoute(10, null, 0) },
            memory = ExitRefresh.Memory()) { false }
        val controller = create()
        controller.setForeground(true)
        shadowOf(Looper.getMainLooper()).idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
        val label = activity.getString(R.string.exit_probe_disable)
        checkNotNull(find(activity.window.decorView) { it is TextView && it.text == label }).performClick()
        controller.setForeground(false)
        shadowOf(Looper.getMainLooper()).idleFor(7000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(UiStore(activity).automaticExitCheck)
        assertFalse(UiStore(activity).needsExitNotice)
        val next = create()
        next.setForeground(true)
        next.refresh.networkChanged()
        next.refresh.selected("a", "b", true)
        next.refresh.serviceChanged(false)
        advanceUntilIdle()
        assertEquals(0, calls)
        assertEquals(0, localReads)
        next.showDetails()
        layout()
        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        layout()
        advanceUntilIdle()
        assertEquals(1, calls)
        assertFalse(UiStore(activity).automaticExitCheck)
        next.setForeground(false)
        host.pause().stop().destroy()
    }

    @Test fun confirmedRouteSurvivesActivityReplacementUntilBackendSelectionChanges() = runTest {
        var calls = 0
        var route = ExitRoute(10, 1000, 1)
        val memory = ExitRefresh.Memory<ExitIpController.Observation>()
        val scope = this
        fun open(activity: Activity): ExitIpController {
            activity.setTheme(R.style.AppThemeLight)
            page = MainDesign(activity)
            activity.setContentView(page.root)
            layout()
            return ExitIpController(scope, page, UiStore(activity), StatusClient(activity), lookup = {
                calls++
                ExitIpController.Observation(ExitSource.SIGMA, ExitIpProbe.Result(
                    "203.0.113.7", "JP", "Example", ExitIpProbe.Type.UNKNOWN, null))
            }, identify = { route }, memory = memory) { true }
        }
        val first = Robolectric.buildActivity(Activity::class.java).setup()
        UiStore(first.get()).automaticExitCheck = true
        val original = open(first.get())
        original.setForeground(true)
        advanceUntilIdle()
        assertEquals(1, calls)
        original.setForeground(false)
        original.setForeground(true)
        runCurrent()
        assertTrue(original.refresh.restored)
        original.setForeground(false)
        first.pause().stop().destroy()

        val second = Robolectric.buildActivity(Activity::class.java).setup()
        val restored = open(second.get())
        restored.setForeground(true)
        runCurrent()
        assertTrue(restored.refresh.restored)
        assertEquals(1, calls)
        restored.setForeground(false)
        route = route.copy(revision = 2)
        restored.setForeground(true)
        advanceUntilIdle()
        assertFalse(restored.refresh.restored)
        assertEquals(2, calls)
        restored.tap()
        advanceUntilIdle()
        assertEquals(3, calls)
        restored.setForeground(false)
        second.pause().stop().destroy()
    }

    @Test fun committedLayoutControlsRequestsAcrossActivityInstances() = runTest {
        var calls = 0
        var cancelled = 0
        var route = ExitRoute(1, 100, 1)
        val memory = ExitRefresh.Memory<ExitIpController.Observation>()
        val scope = this
        fun open(activity: Activity): ExitIpController {
            activity.setTheme(R.style.AppThemeLight)
            page = MainDesign(activity)
            activity.setContentView(page.root)
            layout()
            return ExitIpController(scope, page, UiStore(activity), StatusClient(activity), lookup = {
                if (++calls == 1) try {
                    awaitCancellation()
                } finally {
                    cancelled++
                }
                null
            }, identify = { route }, memory = memory) { true }
        }
        val first = Robolectric.buildActivity(Activity::class.java).setup()
        val store = UiStore(first.get())
        store.automaticExitCheck = true
        val before = store.dashboardLayout
        val original = open(first.get())
        original.setForeground(true)
        advanceTimeBy(700)
        assertEquals(1, calls)

        showExit(false)
        assertTrue(page.exitVisible)
        tap(R.id.widget_cancel)
        assertEquals(View.VISIBLE, page.root.findViewById<View>(R.id.exit_controls)!!.visibility)
        assertEquals(before, store.dashboardLayout)
        assertEquals(0, cancelled)

        showExit(false)
        tap(R.id.widget_edit)
        // Leave DashboardChanged unconsumed, as when the activity is busy with a binder call.
        runCurrent()
        assertEquals(1, cancelled)
        assertFalse(page.exitVisible)
        assertTrue(store.automaticExitCheck)
        assertNotEquals(before, store.dashboardLayout)
        original.refresh.selected("A", "B", true)
        original.refresh.routeChanged() // ServiceRecreated
        original.setForeground(false)
        original.setForeground(true)
        advanceUntilIdle()
        assertEquals(1, calls)
        original.setForeground(false)
        first.pause().stop().destroy()

        val second = Robolectric.buildActivity(Activity::class.java).setup()
        val restored = open(second.get())
        assertFalse(page.exitVisible)
        restored.setForeground(true)
        restored.refresh.selected("B", "C", true)
        restored.refresh.routeChanged()
        restored.refresh.manual()
        advanceUntilIdle()
        assertEquals(1, calls)
        showExit(true)
        advanceUntilIdle()
        assertEquals(1, calls)
        tap(R.id.widget_edit)
        assertTrue(page.exitVisible)
        advanceUntilIdle()
        assertEquals(2, calls)
        route = route.copy(revision = 2)
        restored.refresh.selected("C", "D", true)
        advanceUntilIdle()
        assertEquals(3, calls)
        restored.setForeground(false)
        second.pause().stop().destroy()
    }

    @Test fun sameAddressStillShowsTheObservedSystemRouteWithoutChangingPowerOrGeometry() = runTest {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        activity.setTheme(R.style.AppThemeDark)
        page = MainDesign(activity)
        activity.setContentView(page.root)
        page.finishPowerRequest(false)
        layout()
        val store = UiStore(activity)
        store.automaticExitCheck = true
        var key = ExitRoute(9, null, 0)
        val proxy = ExitProxy("gateway.invalid", 8080, null, emptyList())
        var calls = 0
        val controller = ExitIpController(this, page, store, StatusClient(activity), lookup = {
            calls++
            ExitIpController.Observation(key.source, ExitIpProbe.Result(
                "203.0.113.7", "JP", "Example", ExitIpProbe.Type.RESIDENTIAL, 91))
        }, identify = { key }, memory = ExitRefresh.Memory()) { false }
        val card = page.root.findViewById<View>(R.id.status_card)!!
        val height = card.height
        val power = card.findViewById<TextView>(R.id.service_status)!!
        val idle = power.text
        val label = card.findViewById<TextView>(R.id.exit_probe_scope)!!
        controller.setForeground(true)
        for ((next, text) in listOf(
            key to R.string.path_system,
            key.copy(systemVpn = true) to R.string.path_system_vpn,
            key.copy(systemVpn = true, proxy = proxy) to R.string.path_system_both,
            key.copy(proxy = proxy) to R.string.path_system_proxy,
        )) {
            key = next
            controller.refresh.networkChanged()
            advanceUntilIdle()
            layout()
            assertEquals(activity.getString(text), label.text.toString())
            assertEquals(idle, power.text)
            assertEquals(height, card.height)
            assertNull(page.pendingPowerTarget)
        }
        assertEquals(4, calls)
        tap(R.id.exit_probe_row)
        assertEquals(MainDesign.Request.CheckExitIp, page.requests.tryReceive().getOrNull())
        controller.tap()
        advanceUntilIdle()
        layout()
        assertEquals(5, calls)
        tap(R.id.exit_probe_info)
        assertEquals(MainDesign.Request.ExitIpDetails, page.requests.tryReceive().getOrNull())
        controller.showDetails()
        val dialog = ShadowDialog.getLatestDialog()
        val message = dialog.window!!.decorView.findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertTrue(message.contains(activity.getString(R.string.path_system_proxy)))
        assertTrue(message.contains("api.ipquery.io"))
        assertFalse(message.contains("gateway.invalid"))
        dialog.dismiss()
        controller.setForeground(false)
        host.pause().stop().destroy()
    }
}

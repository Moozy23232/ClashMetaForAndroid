package com.github.kr328.clash.design.view

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.GroupedProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyMenu
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.ui.Surface
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class ProxyRefreshTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val config = ProxyViewConfig(controller.get().apply { setTheme(R.style.AppThemeLight) }, 2)
    private val scope = MainScope()
    private val data = List(174) { i -> Proxy("n$i", "n$i", "TLS", "AnyTLS", 10 + i, false) }

    @After fun tearDown() {
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private fun runOnMain(block: suspend () -> Unit) {
        val work = scope.async(Dispatchers.Main.immediate) { block() }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!work.isCompleted) {
            check(System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1L)
        }
        runBlocking { work.await() }
    }

    private class Changes : RecyclerView.AdapterDataObserver() {
        var resets = 0
        override fun onChanged() { resets++ }
        val positions = mutableListOf<Int>()
        val removed = mutableListOf<IntRange>()
        val inserted = mutableListOf<IntRange>()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            removed += positionStart until positionStart + itemCount
        }
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            inserted += positionStart until positionStart + itemCount
        }
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            positions.addAll(positionStart until positionStart + itemCount)
        }
    }

    @Test fun unchangedSnapshotsAndOneLatencyResultOnlyPublishNecessaryRows() = runOnMain {
        val owner = ProxyState("n1")
        val pages = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(pages)) {}
        val grid = GroupedProxyAdapter(config, listOf("A", "B"), 0, { _, _ -> }, { _, _ -> }, {}, {}, {})
        val vertical = Changes()
        val horizontal = Changes()
        pages.registerAdapterDataObserver(horizontal)
        grid.registerAdapterDataObserver(vertical)
        suspend fun publish(rows: List<Proxy>, change: Boolean) {
            assertEquals(change, grid.updateGroup(0, rows, true, owner, emptyMap()))
            assertEquals(change, pager.updateAdapter(0, rows, true, owner, emptyMap()))
        }
        publish(emptyList(), true)
        publish(emptyList(), false)
        publish(data, true)
        val before = pages.states
        before[5].testing = true
        vertical.positions.clear()
        horizontal.positions.clear()
        publish(data.map { it.copy() }, false)
        assertSame(before, pages.states)
        assertTrue(before[5].testing)
        assertTrue(vertical.positions.isEmpty() && horizontal.positions.isEmpty())

        val result = data.toMutableList().apply { set(7, data[7].copy(delay = 65535)) }
        publish(result, true)
        assertEquals(listOf(8), vertical.positions)
        assertEquals(listOf(7), horizontal.positions)
        assertTrue(pages.states[7].failed)
        assertFalse(before[7].failed)
        assertSame(before[5], pages.states[5])
        assertTrue(pages.states[5].testing)
        assertEquals(175, grid.headerPosition(1))
        horizontal.removed.clear()
        horizontal.inserted.clear()
        horizontal.positions.clear()
        publish(result.take(6), true)
        assertEquals(listOf(6 until 174), horizontal.removed)
        assertTrue(horizontal.inserted.isEmpty() && horizontal.positions.isEmpty())
        publish(result, true)
        assertEquals(listOf(6 until 174), horizontal.inserted)
        assertTrue(horizontal.positions.isEmpty())
        grid.toggle(0)
        publish(result.reversed().dropLast(3), true)
        assertEquals(1, grid.headerPosition(1))
        grid.toggle(0)
        assertEquals(172, grid.headerPosition(1))
        assertEquals("n173", grid.source(0).states.first().proxy.name)
    }

    @Test fun changingColumnsRelaysOutTheSameLoadedPage() {
        val owner = ProxyState("n1")
        val rows = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(rows)) {}
        val activity = controller.get()
        val holder = pager.onCreateViewHolder(FrameLayout(activity), 0)
        pager.onBindViewHolder(holder, 0)
        val grid = holder.recyclerView
        grid.itemAnimator = null
        activity.setContentView(holder.root)
        val width = View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(840, View.MeasureSpec.EXACTLY)
        for (columns in listOf(2, 1, 3, 2)) {
            config.proxyLine = columns
            runOnMain { assertTrue(pager.updateAdapter(0, data, true, owner, emptyMap())) }
            shadowOf(Looper.getMainLooper()).idleFor(48, TimeUnit.MILLISECONDS)
            holder.root.measure(width, height)
            holder.root.layout(0, 0, 390, 840)
            val top = grid.getChildAt(0).top
            assertEquals(columns, (0 until grid.childCount).count { grid.getChildAt(it).top == top })
            runOnMain { assertFalse(pager.updateAdapter(0, data, true, owner, emptyMap())) }
        }
    }

    @Test fun menuChangesOnlyTheGridAndStillReloadsWhenSorting() {
        val activity = controller.get()
        val anchor = View(activity)
        val store = UiStore(activity)
        store.proxyLine = 2
        store.proxyGrouped = true
        val requests = Channel<ProxyDesign.Request>(Channel.UNLIMITED)
        val changed = mutableListOf<Int>()
        val controller = ProxyMenu(activity, anchor, null, store, requests) {
            changed += store.proxyLine
        }
        val menu = PopupMenu(activity, anchor).apply { inflate(R.menu.menu_proxy) }.menu
        fun choose(id: Int) = assertTrue(controller.onMenuItemClick(menu.findItem(id)))
        listOf(R.id.single, R.id.multiple, R.id.doubles, R.id.doubles).forEach(::choose)
        assertEquals(listOf(1, 3, 2), changed)
        assertTrue(menu.findItem(R.id.doubles).isChecked)
        assertTrue(requests.tryReceive().isFailure)
        choose(R.id.delay)
        assertEquals(ProxyDesign.Request.ReloadAll, requests.tryReceive().getOrThrow())
        choose(R.id.proxy_layout_tabs)
        assertEquals(ProxyDesign.Request.ReLaunch, requests.tryReceive().getOrThrow())
        assertFalse(store.proxyGrouped)
        requests.close()
    }

    @Test fun localColumnsKeepLoadedAndFoldedStateAndDoNotWidenTheNextDelayUpdate() = runOnMain {
        val owner = ProxyState("n1")
        val rows = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(rows)) {}
        val grid = GroupedProxyAdapter(config, listOf("A", "B"), 0, { _, _ -> }, { _, _ -> }, {}, {}, {})
        val vertical = Changes()
        val horizontal = Changes()
        rows.registerAdapterDataObserver(horizontal)
        grid.registerAdapterDataObserver(vertical)
        pager.updateAdapter(0, data, true, owner, emptyMap())
        grid.updateGroup(0, data, true, owner, emptyMap())
        grid.updateGroup(1, data, true, owner, emptyMap())
        val selected = rows.states[1]
        val folded = grid.source(1).states
        selected.testing = true
        selected.update(true)
        for ((step, columns) in listOf(1, 3, 2).withIndex()) {
            config.proxyLine = columns
            horizontal.positions.clear()
            vertical.positions.clear()
            pager.updateColumns()
            grid.updateColumns()
            assertEquals(step + 1, horizontal.resets)
            assertEquals((0 until grid.itemCount).toList(), vertical.positions)
            assertEquals(data.size + 2, grid.itemCount)
            assertSame(folded, grid.source(1).states)
            assertSame(selected, rows.states[1])
            assertTrue(selected.testing && selected.selected)
        }
        horizontal.positions.clear()
        vertical.positions.clear()
        val result = data.toMutableList().apply { set(7, data[7].copy(delay = 456)) }
        pager.updateAdapter(0, result, true, owner, emptyMap())
        grid.updateGroup(0, result, true, owner, emptyMap())
        assertEquals(3, horizontal.resets)
        assertEquals(listOf(7), horizontal.positions)
        assertEquals(listOf(8), vertical.positions)
        grid.toggle(1)
        assertEquals(2 * data.size + 2, grid.itemCount)
    }

    @Test fun localColumnReflowDoesNotAnimateCardsThroughOneAnother() {
        val activity = controller.get()
        val rows = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(rows)) {}
        val holder = pager.onCreateViewHolder(FrameLayout(activity), 0)
        pager.onBindViewHolder(holder, 0)
        val grid = holder.recyclerView
        activity.setContentView(holder.root)
        runOnMain { pager.updateAdapter(0, data, true, ProxyState("n1"), emptyMap()) }
        fun place() {
            holder.root.measure(
                View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(840, View.MeasureSpec.EXACTLY)
            )
            holder.root.layout(0, 0, 390, 840)
        }
        place()
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        for (columns in listOf(1, 3, 2)) {
            config.proxyLine = columns
            pager.updateColumns()
            repeat(18) {
                shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                place()
                val first = grid.getChildAt(0)
                assertEquals(columns, (0 until grid.childCount).count { grid.getChildAt(it).top == first.top })
                for (i in 0 until grid.childCount) {
                    val card = grid.getChildAt(i)
                    assertEquals(0f, card.translationX, 0f)
                    assertEquals(0f, card.translationY, 0f)
                    assertEquals(1f, card.alpha, 0f)
                }
            }
        }
    }

    @Test fun anOlderWorkerCannotPublishAStaleGroupOrDeclareItReady() = runOnMain {
        val rows = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(rows)) {}
        val owner = ProxyState("n1")
        val release = java.util.concurrent.CountDownLatch(1)
        val delayed = object : AbstractList<Proxy>() {
            override val size = 1
            override fun get(index: Int): Proxy {
                check(release.await(5, TimeUnit.SECONDS))
                return data.first()
            }
        }
        coroutineScope {
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                pager.updateAdapter(0, delayed, true, owner, emptyMap())
            }
            val newer = async(start = CoroutineStart.UNDISPATCHED) {
                pager.updateAdapter(0, listOf(data[1]), true, owner, emptyMap())
            }
            release.countDown()
            assertFalse(first.await())
            assertTrue(newer.await())
            assertEquals("n1", rows.states.single().proxy.name)
        }
    }

    @Test fun sharedNamesKeepTheLiveSelectionAndDoNotInheritAnOldOwner() = runOnMain {
        val rows = ProxyAdapter(config, {})
        val pager = ProxyPageAdapter(Surface(), config, listOf(rows)) {}
        val members = listOf(data[0], data[1].copy(isGroup = true, type = "Selector"))
        var owner = ProxyState("n0")
        var link = ProxyState("A")
        suspend fun publish(selectable: Boolean = true) =
            pager.updateAdapter(0, members, selectable, owner, mapOf("n1" to link))

        assertTrue(publish())
        val first = rows.states
        first.forEach { it.update(true) }
        assertTrue(first[0].selected)
        owner.now = "n1"
        assertTrue(publish())
        rows.states.forEach { it.update(true) }
        assertFalse(rows.states[0].selected)
        assertTrue(rows.states[1].selected)
        link = ProxyState("A")
        assertTrue(publish())
        assertNotSame(first[1], rows.states[1])
        assertSame(first[0], rows.states[0])
        link.now = "B"
        rows.states[1].update(true)
        assertEquals("Selector(B)", rows.states[1].subtitle)
        owner = ProxyState("n1")
        assertTrue(publish())
        assertNotSame(first[0], rows.states[0])
        assertTrue(publish(selectable = false))
        assertFalse(rows.selectable)
        assertFalse(publish(selectable = false))
        members[1].isGroup = false
        assertTrue(publish(selectable = false))
        assertEquals("TLS", rows.states[1].subtitle)
    }
}

package com.github.kr328.clash.util

import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.design.model.ProxyState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ProxyGroupReadsTest {
    private val states = List(31) { ProxyState("A") }
    private val entered = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private var calls = 0
    private var active = 0
    private var peak = 0
    private val shown = mutableMapOf<Int, String>()

    // Let already dispatched reads return after cancellation, just like a slow Binder.
    private suspend fun result(name: String): ProxyGroup {
        calls++
        active++
        peak = maxOf(peak, active)
        if (calls == 10) entered.complete(Unit)
        try {
            withContext(NonCancellable) { withTimeout(5_000) { release.await() } }
        } finally {
            active--
        }
        return ProxyGroup("Selector", emptyList(), name)
    }

    private fun display(index: Int, group: ProxyGroup) {
        assertNull(shown.put(index, group.now))
    }

    @Test fun replacingSortDuringTheFirstTenReadsDropsQueuedWorkAndPublishesTheLastOrder() = runBlocking {
        val reads = ProxyGroupReads(this)
        fun sort(name: String) = reads.refresh(states, { true }, { result(name) }, ::display)
        sort("default")
        withTimeout(5_000) { entered.await() }
        sort("delay")
        repeat(3) { yield() }
        sort("title")
        repeat(3) { yield() }
        assertEquals(10, calls)
        release.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(10, peak)
        assertEquals(41, calls)
        assertEquals(states.indices.toSet(), shown.keys)
        assertTrue(shown.values.all { it == "title" })
        assertTrue(states.all { it.now == "title" })
        assertFalse(reads.interrupted)
    }

    @Test fun stoppingIgnoresLateRepliesAndResumingReadsFreshGroupsOnce() = runBlocking {
        val reads = ProxyGroupReads(this)
        reads.refresh(states, { true }, { result("old") }, ::display)
        withTimeout(5_000) { entered.await() }
        reads.stop()
        assertTrue(reads.interrupted)
        release.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(10, calls)
        assertTrue(shown.isEmpty())
        assertTrue(states.all { it.now == "A" })
        reads.refresh(states, { true }, { result("current") }, ::display)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(41, calls)
        assertEquals(states.indices.toSet(), shown.keys)
        assertTrue(states.all { it.now == "current" })
        reads.stop()
        assertFalse(reads.interrupted)
    }

    @Test fun visibilityChangesDuringAReadAlsoGateWorkBeforeTheStopEvent() = runBlocking {
        var visible = false
        val reads = ProxyGroupReads(this)
        fun refresh() = reads.refresh(states, { visible }, { result("late") }, ::display)
        refresh()
        assertTrue(reads.interrupted)
        assertEquals(0, calls)
        visible = true
        refresh()
        withTimeout(5_000) { entered.await() }
        visible = false
        release.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertTrue(reads.interrupted)
        assertEquals(10, calls)
        assertTrue(shown.isEmpty())
        reads.refresh(emptyList(), { false }, { error("empty") }, ::display)
        assertFalse(reads.interrupted)
    }

    @Test fun acceptedTapAndRoundTripBeatOldSelectionWithoutLosingFreshRows() = runBlocking {
        val reads = ProxyGroupReads(this)
        reads.refresh(states, { true }, { result("C") }, ::display)
        withTimeout(5_000) { entered.await() }
        fun accept(index: Int, name: String) {
            reads.selected(index)
            states[index].now = name
        }
        accept(0, "B")
        accept(1, "B")
        accept(1, "A")
        release.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(31, calls)
        assertEquals(31, shown.size)
        assertEquals("B", states[0].now)
        assertEquals("A", states[1].now)
        // No accepted choice in the third group. Its real selector must still win.
        assertEquals("C", states[2].now)
    }
}

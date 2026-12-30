package com.github.kr328.clash.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException

@OptIn(ExperimentalCoroutinesApi::class)
class ExitRefreshTest {
    private val direct = ExitRoute(network = 1, session = null, revision = 0)
    private val vpn = ExitRoute(network = 2, session = 100, revision = 1)

    @Test fun explicitConsentAndManualChecks() = runTest {
        var calls = 0
        var enabled = false
        val memory = ExitRefresh.Memory<Int>()
        val refresh = ExitRefresh(this, { enabled }, { direct }, { ++calls }, memory) {}
        refresh.start()
        refresh.selected("a", "b", true)
        advanceUntilIdle()
        assertEquals(0, calls)
        refresh.manual()
        advanceUntilIdle()
        assertEquals(1, calls)
        assertNull(memory.last)
        enabled = true
        refresh.routeChanged()
        enabled = false
        advanceUntilIdle()
        assertEquals(1, calls)
        refresh.stop()
        refresh.manual()
        advanceUntilIdle()
        assertEquals(1, calls)
    }

    @Test fun resumeOrRecreationOnlyRechecksLocallyUntilActualChange() = runTest {
        var key = vpn
        var calls = 0
        var enabled = true
        val memory = ExitRefresh.Memory<Int>()
        val states = mutableListOf<ExitRefresh.State<Int>>()
        fun screen() = ExitRefresh(this, { enabled }, { key }, { ++calls }, memory, states::add)
        val first = screen()
        first.start()
        advanceUntilIdle()
        assertEquals(1, calls)
        first.stop()
        states.clear()
        first.start()
        advanceUntilIdle()
        assertEquals(listOf(ExitRefresh.State.Success(1)), states)
        assertTrue(first.restored)
        first.stop()
        val next = screen()
        states.clear()
        next.start()
        next.selected("a", "a", true)
        next.selected("a", "b", false)
        advanceTimeBy(3_600_000)
        assertEquals(listOf(ExitRefresh.State.Success(1)), states)
        assertEquals(1, calls)
        next.stop()
        key = key.copy(revision = 2)
        next.start()
        advanceUntilIdle()
        assertEquals(2, calls)
        assertFalse(next.restored)
        key = key.copy(revision = 3)
        next.selected("a", "b", true)
        advanceTimeBy(500)
        key = key.copy(revision = 4)
        next.selected("b", "c", true)
        advanceTimeBy(500)
        assertEquals(2, calls)
        advanceUntilIdle()
        assertEquals(3, calls)
        next.manual()
        advanceUntilIdle()
        assertEquals(4, calls)
        enabled = false
        next.clear()
        next.stop()
        next.start()
        advanceUntilIdle()
        assertEquals(4, calls)
        assertNull(memory.last)
    }

    @Test fun rejectedStartKeepsTheOriginalRouteAndRealTransitionsCheckOnce() = runTest {
        var key = direct
        var calls = 0
        val states = mutableListOf<ExitRefresh.State<Int>>()
        val refresh = ExitRefresh(this, { true }, { key }, { ++calls }, ExitRefresh.Memory(), states::add)
        refresh.start()
        advanceUntilIdle()
        refresh.suspendDisplay()
        assertEquals(ExitRefresh.State.Idle, states.last())
        refresh.routeChanged() // rejected start
        advanceUntilIdle()
        assertEquals(1, calls)
        key = vpn
        refresh.serviceChanged(true)
        advanceTimeBy(3000)
        assertEquals(1, calls)
        refresh.routeChanged() // configuration actually applied
        advanceTimeBy(450)
        refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(2, calls)
        for (newRoute in listOf(vpn.copy(session = 200), vpn.copy(transports = 3), direct)) {
            key = newRoute
            refresh.serviceChanged(key.session != null)
            refresh.routeChanged()
            advanceUntilIdle()
        }
        assertEquals(5, calls)
        refresh.stop()
        key = direct.copy(network = 4)
        refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(5, calls)
        refresh.start()
        advanceUntilIdle()
        assertEquals(6, calls)
    }

    @Test fun inFlightResultsCannotOutliveTheirOwnerOrReplaceANewerSelection() = runTest {
        var key = vpn
        var calls = 0
        var cancelled = 0
        val states = mutableListOf<ExitRefresh.State<Int>>()
        val memory = ExitRefresh.Memory<Int>()
        val old = ExitRefresh(this, { true }, { key }, {
            val n = ++calls
            withContext(NonCancellable) { delay(2000) }
            n
        }, memory, states::add)
        old.start()
        advanceTimeBy(700)
        old.stop()
        val current = ExitRefresh(this, { true }, { key }, {
            val n = ++calls
            if (n == 2 || n == 4) try { awaitCancellation() } finally { cancelled++ }
            n
        }, memory, states::add)
        current.start()
        advanceTimeBy(700)
        key = key.copy(revision = 5)
        current.selected("A", "B", true)
        advanceUntilIdle()
        assertEquals(1, cancelled)
        assertEquals(listOf(ExitRefresh.State.Success(3)), states.filterIsInstance<ExitRefresh.State.Success<Int>>())
        current.manual()
        runCurrent()
        current.stop()
        advanceUntilIdle()
        assertEquals(2, cancelled)
        assertEquals(ExitRefresh.State.Idle, states.last())
        assertEquals(key to ExitRefresh.State.Success(3), memory.last)
    }

    @Test fun errorsTimeoutAndMissingRouteNeverRetryOnResume() = runTest {
        var key: ExitRoute? = null
        var calls = 0
        val states = mutableListOf<ExitRefresh.State<String>>()
        val refresh = ExitRefresh(this, { true }, { key }, {
            when (++calls) {
                1 -> throw UnknownHostException("private.invalid")
                2 -> awaitCancellation()
                else -> "ok"
            }
        }, ExitRefresh.Memory(), states::add)
        refresh.start()
        advanceUntilIdle()
        assertEquals(ExitRefresh.State.Unavailable(ExitBlock.DEFAULT), states.last())
        assertEquals(0, calls)
        key = vpn
        for (problem in listOf(NetworkProblem.DNS, NetworkProblem.TIMEOUT)) {
            refresh.manual()
            advanceUntilIdle()
            assertEquals(ExitRefresh.State.Failed(problem), states.last())
            refresh.stop()
            states.clear()
            refresh.start()
            advanceUntilIdle()
            assertEquals(listOf(ExitRefresh.State.Failed(problem)), states)
        }
        assertEquals(2, calls)
        refresh.manual()
        advanceUntilIdle()
        assertEquals(3, calls)
        assertEquals(ExitRefresh.State.Success("ok"), states.last())
    }

    @Test fun switchingDuringAnUnobservedRequestNeverCachesOrShowsItsOutput() = runTest {
        var key = vpn
        val memory = ExitRefresh.Memory<Int>()
        val states = mutableListOf<ExitRefresh.State<Int>>()
        val refresh = ExitRefresh(this, { true }, { key }, { key = direct; 1 }, memory, states::add)
        refresh.start()
        advanceUntilIdle()
        assertNull(memory.last)
        assertEquals(ExitRefresh.State.Unavailable(ExitBlock.CHANGED), states.last())
    }
}

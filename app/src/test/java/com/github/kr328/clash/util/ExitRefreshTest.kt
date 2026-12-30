package com.github.kr328.clash.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExitRefreshTest {
    @Test fun explicitConsentAndManualChecks() = runTest {
        var calls = 0
        var enabled = false
        val refresh = ExitRefresh(this, { enabled }, { ++calls }) {}
        refresh.start()
        refresh.selected("a", "b", true)
        advanceUntilIdle()
        assertEquals(0, calls)
        refresh.manual()
        advanceUntilIdle()
        assertEquals(1, calls)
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

    @Test fun oncePerForegroundAndConfirmedSelection() = runTest {
        var calls = 0
        val refresh = ExitRefresh(this, { true }, { ++calls }) {}
        refresh.start()
        advanceUntilIdle()
        refresh.start()
        refresh.selected("a", "a", true)
        refresh.selected("a", "b", false)
        advanceTimeBy(3_600_000)
        assertEquals(1, calls)
        refresh.selected("a", "b", true)
        advanceTimeBy(500)
        refresh.selected("b", "c", true)
        advanceTimeBy(500)
        assertEquals(1, calls)
        advanceUntilIdle()
        assertEquals(2, calls)
        refresh.stop()
        refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(2, calls)
        refresh.start()
        advanceUntilIdle()
        assertEquals(3, calls)
    }

    @Test fun startupAndProfileEventsCoalesceAndStopClearsResult() = runTest {
        val states = mutableListOf<ExitRefresh.State<String>>()
        var running = false
        var calls = 0
        val refresh = ExitRefresh(this, { true }, {
            calls++
            if (running) "vpn" else "system"
        }, states::add)
        refresh.start()
        running = true
        refresh.serviceChanged(running)
        // Deliberately slower than debounce. Never probe before ProfileLoaded.
        advanceTimeBy(3000)
        assertEquals(0, calls)
        refresh.routeChanged()
        advanceTimeBy(450)
        refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(ExitRefresh.State.Success("vpn"), states.last())
        running = false
        refresh.serviceChanged(running)
        assertEquals(ExitRefresh.State.Idle, states.last())
        advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(ExitRefresh.State.Success("system"), states.last())
    }

    @Test fun cancelInFlightAndDropStaleResults() = runTest {
        var calls = 0
        var cancelled = 0
        val states = mutableListOf<ExitRefresh.State<Int>>()
        val refresh = ExitRefresh(this, { true }, {
            val n = ++calls
            try {
                delay(5000)
                n
            } finally {
                if (n != 2) cancelled++
            }
        }, states::add)
        refresh.start()
        advanceTimeBy(700)
        refresh.selected("a", "b", true)
        advanceUntilIdle()
        assertEquals(1, cancelled)
        assertEquals(listOf(ExitRefresh.State.Success(2)), states.filterIsInstance<ExitRefresh.State.Success<Int>>())
        refresh.manual()
        runCurrent()
        refresh.stop()
        advanceUntilIdle()
        assertEquals(2, cancelled)
        assertEquals(ExitRefresh.State.Idle, states.last())
    }

    @Test fun errorsTimeoutAndMissingRouteNeverRetry() = runTest {
        val states = mutableListOf<ExitRefresh.State<String>>()
        var n = 0
        val refresh = ExitRefresh(this, { true }, {
            when (++n) {
                1 -> null
                2 -> error("offline")
                3 -> awaitCancellation()
                else -> "ok"
            }
        }, states::add)
        refresh.start()
        advanceUntilIdle()
        assertEquals(ExitRefresh.State.Unavailable, states.last())
        repeat(2) {
            refresh.manual()
            advanceUntilIdle()
            assertEquals(ExitRefresh.State.Failed, states.last())
        }
        refresh.manual()
        advanceUntilIdle()
        assertEquals(4, n)
        assertEquals(ExitRefresh.State.Success("ok"), states.last())
    }
}

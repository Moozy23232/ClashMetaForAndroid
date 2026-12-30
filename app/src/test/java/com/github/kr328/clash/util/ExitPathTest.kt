package com.github.kr328.clash.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExitPathTest {
    private val cell = ExitNetwork(
        7, 1, internet = true, notVpn = true, vpn = false,
        owner = ExitNetwork.Owner.UNKNOWN, proxy = false, bound = false
    )
    private val tunnel = cell.copy(handle = 9, transports = 17, vpn = true, notVpn = false,
        owner = ExitNetwork.Owner.OURS)
    private fun ExitNetwork.stopped() = check(false, false, false, null, 0)

    @Test fun stoppedAppRequiresAnUnboundInternetDefault() {
        assertEquals(ExitRoute(7, null, 0, 1), cell.stopped())
        assertEquals(ExitBlock.PROXY, cell.copy(proxy = true).stopped())
        assertEquals(ExitBlock.BOUND, cell.copy(bound = true).stopped())
        assertEquals(ExitBlock.CAPABILITIES, cell.copy(internet = false).stopped())
        assertEquals(ExitBlock.CAPABILITIES, cell.copy(notVpn = false).stopped())
        assertEquals(ExitBlock.RELEASING, tunnel.stopped())
        val other = tunnel.copy(owner = ExitNetwork.Owner.OTHER)
        assertEquals(ExitBlock.OTHER_VPN, other.stopped())
        assertEquals(ExitBlock.OTHER_VPN, other.check(true, true, true, 12, 3))
        assertEquals(ExitBlock.SERVICE, cell.check(false, true, false, 12, 3))
        assertEquals(ExitBlock.SERVICE, tunnel.check(true, true, false, 12, 3))
        assertEquals(ExitBlock.CAPABILITIES, cell.check(true, true, true, 12, 3))
        assertEquals(ExitRoute(9, 12, 3, 17), tunnel.check(true, true, true, 12, 3))
    }

    @Test fun stopBroadcastBeforeDefaultRecoversWithoutACallback() = runTest {
        for (gap in listOf(1000L, 2000L, 3000L)) {
            val since = testScheduler.currentTime
            var reads = 0
            val sent = mutableListOf<ExitRoute>()
            val memory = ExitRefresh.Memory<Int>()
            val refresh = ExitRefresh(this, { true }, {
                reads++
                val age = testScheduler.currentTime - since
                when {
                    age >= gap -> cell.stopped()
                    age < 800 -> tunnel.stopped()
                    age < 1200 -> ExitBlock.DEFAULT
                    age < 1800 -> ExitBlock.SERVICE
                    else -> ExitBlock.CAPABILITIES
                }
            }, { sent.add(it); 1 }, memory) {}
            refresh.start()
            refresh.serviceChanged(false)
            advanceTimeBy(gap)
            assertTrue(sent.isEmpty())
            advanceUntilIdle()
            assertEquals(listOf(cell.stopped()), sent)
            assertTrue(reads in 3..6)
            assertEquals(cell.stopped(), memory.last?.first)
            refresh.stop()
        }
    }

    @Test fun defaultLostDuringShutdownAndNoisyCallbacksShareOneBudget() = runTest {
        var reads = 0
        var calls = 0
        val refresh = ExitRefresh(this, { true }, {
            reads++
            if (testScheduler.currentTime < 3000) ExitBlock.DEFAULT else cell.stopped()
        }, { ++calls }, ExitRefresh.Memory()) {}
        refresh.start()
        refresh.serviceChanged(false)
        repeat(12) {
            advanceTimeBy(150)
            refresh.networkChanged()
        }
        assertEquals(0, calls)
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(6, reads)
    }

    @Test fun lateDuplicateCallbacksDuringHttpDoNotRestartIt() = runTest {
        val events = ExitNetworkEvents()
        assertTrue(events.update(tunnel))
        var calls = 0
        val refresh = ExitRefresh(this, { true }, {
            if (testScheduler.currentTime < 1000) tunnel.stopped() else cell.stopped()
        }, {
            calls++
            events.update(cell)
            delay(1800)
            "ok"
        }, ExitRefresh.Memory()) {}
        refresh.start()
        refresh.serviceChanged(false)
        advanceTimeBy(1500)
        assertEquals(1, calls)
        repeat(15) {
            if (events.update(cell.copy())) refresh.networkChanged()
            advanceTimeBy(100)
        }
        advanceUntilIdle()
        assertEquals(1, calls)
        assertTrue(events.update(cell.copy(internet = false)))
        assertTrue(events.update(cell))
        assertTrue(events.update(cell.copy(proxy = true)))
        assertFalse(events.update(cell.copy(proxy = true)))
    }

    @Test fun boundedLocalRetriesNeverCacheOrContactAnUnconfirmedRoute() = runTest {
        for (block in ExitBlock.values()) {
            var reads = 0
            var lookups = 0
            val memory = ExitRefresh.Memory<Int>()
            val rendered = mutableListOf<ExitRefresh.State<Int>>()
            val refresh = ExitRefresh(this, { true }, { ++reads; block }, { ++lookups }, memory, rendered::add)
            refresh.start()
            advanceUntilIdle()
            assertEquals(if (block.transient) 5 else 1, reads)
            assertEquals(0, lookups)
            assertEquals(ExitRefresh.State.Unavailable(block), rendered.last())
            assertNull(memory.last)
            refresh.stop()
        }
    }

    @Test fun backgroundHideRevokeAndRestartCancelLocalRetries() = runTest {
        repeat(4) { event ->
            var enabled = true
            var path: ExitPath = ExitBlock.RELEASING
            var calls = 0
            val refresh = ExitRefresh(this, { enabled }, { path }, { ++calls }, ExitRefresh.Memory()) {}
            refresh.start()
            refresh.serviceChanged(false)
            advanceTimeBy(950)
            when (event) {
                0 -> refresh.stop()
                1 -> refresh.clear()
                2 -> enabled = false
                3 -> refresh.serviceChanged(true)
            }
            path = cell.stopped()
            advanceUntilIdle()
            assertEquals(0, calls)
            if (event == 3) {
                path = tunnel.check(true, true, true, 90, 8)
                refresh.routeChanged()
                advanceUntilIdle()
                assertEquals(1, calls)
            }
        }
    }

    @Test fun manualConsentDoesNotPersistOrRepeatTheExternalCall() = runTest {
        var reads = 0
        var lookups = 0
        val memory = ExitRefresh.Memory<Int>()
        val refresh = ExitRefresh(this, { false }, {
            if (++reads < 3) ExitBlock.SERVICE else cell.stopped()
        }, { ++lookups }, memory) {}
        refresh.start()
        runCurrent()
        assertEquals(0, reads)
        refresh.manual()
        advanceUntilIdle()
        assertEquals(1, lookups)
        assertNull(memory.last)
        refresh.routeChanged()
        advanceUntilIdle()
        assertEquals(1, lookups)
    }
}

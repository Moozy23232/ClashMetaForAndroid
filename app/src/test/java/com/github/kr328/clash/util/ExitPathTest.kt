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
        owner = ExitNetwork.Owner.UNKNOWN, proxy = null, bound = false
    )
    private val tunnel = cell.copy(handle = 9, transports = 17, vpn = true, notVpn = false,
        owner = ExitNetwork.Owner.OURS)
    private fun ExitNetwork.stopped() = check(false, false, false, null, 0)

    @Test fun stoppedAppRequiresAnUnboundInternetDefault() {
        assertEquals(ExitRoute(7, null, 0, 1), cell.stopped())
        assertEquals(ExitBlock.PROXY, cell.copy(proxy = ExitProxy(null, 0, null, emptyList())).stopped())
        assertEquals(ExitBlock.BOUND, cell.copy(bound = true).stopped())
        assertEquals(ExitBlock.CAPABILITIES, cell.copy(internet = false).stopped())
        assertEquals(ExitBlock.CAPABILITIES, cell.copy(notVpn = false).stopped())
        assertEquals(ExitBlock.RELEASING, tunnel.stopped())
        val other = tunnel.copy(owner = ExitNetwork.Owner.OTHER)
        assertEquals(ExitSource.SYSTEM_VPN, (other.stopped() as ExitRoute).source)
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
        assertTrue(events.update(cell.copy(proxy = ExitProxy(null, 0, null, emptyList()))))
        assertFalse(events.update(cell.copy(proxy = ExitProxy(null, 0, null, emptyList()))))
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

    @Test fun stoppedVpnDoesNotRequireOwnerDisclosureOrPinAnyInterface() {
        val token = Any()
        assertSame(token, (tunnel.check(true, true, true, 12, 3) as ExitRoute).networkToPin(token))
        for (owner in listOf(ExitNetwork.Owner.OTHER, ExitNetwork.Owner.UNKNOWN, ExitNetwork.Owner.LEGACY)) {
            val external = tunnel.copy(owner = owner)
            val system = external.stopped() as ExitRoute
            assertEquals(ExitSource.SYSTEM_VPN, system.source)
            assertNull(system.networkToPin(token))
            assertNull(system.session)
            assertEquals(ExitBlock.RELEASING, external.check(false, false, true, null, 0))
            assertEquals(ExitBlock.RELEASING, external.check(false, false, false, null, 0, tunnel.handle))
            assertEquals(ExitBlock.BOUND, external.copy(bound = true).stopped())
            assertEquals(ExitBlock.CAPABILITIES, external.copy(internet = false).stopped())
            if (owner != ExitNetwork.Owner.LEGACY)
                assertTrue(external.check(true, true, true, 12, 3) is ExitBlock)
        }
        assertEquals(ExitSource.SYSTEM, (cell.stopped() as ExitRoute).source)
    }

    @Test fun changingOnlyProxySettingsInvalidatesOnceEvenAcrossActivityRecreation() = runTest {
        val events = ExitNetworkEvents()
        val memory = ExitRefresh.Memory<Int>()
        var path = cell
        val sent = mutableListOf<ExitRoute>()
        fun screen() = ExitRefresh(this, { true }, { path.stopped() }, { key ->
            assertNull(key.networkToPin(Any()))
            sent.add(key)
            sent.size
        }, memory) {}
        var refresh = screen()
        refresh.start()
        val updates = listOf(
            cell,
            cell.copy(proxy = ExitProxy("first.invalid", 8080, null, emptyList())),
            cell.copy(proxy = ExitProxy("second.invalid", 8080, null, emptyList())),
            cell.copy(proxy = ExitProxy("second.invalid", 9080, null, emptyList())),
            cell.copy(proxy = ExitProxy("second.invalid", 9080, null, listOf("bypass.invalid"))),
            cell.copy(proxy = ExitProxy(null, -1, "https://first.invalid/pac", emptyList())),
            cell.copy(proxy = ExitProxy(null, -1, "https://second.invalid/pac", emptyList())),
            tunnel.copy(owner = ExitNetwork.Owner.UNKNOWN,
                proxy = ExitProxy("second.invalid", 8080, null, emptyList())),
            cell
        )
        for ((i, next) in updates.withIndex()) {
            path = next
            assertTrue(events.update(path))
            refresh.networkChanged()
            advanceUntilIdle()
            repeat(8) { assertFalse(events.update(path.copy())) }
            refresh.stop()
            refresh = screen()
            refresh.start()
            advanceUntilIdle()
            assertTrue(refresh.restored)
            assertEquals(i + 1, sent.size)
            assertFalse(sent.last().toString().contains("invalid"))
        }
        assertEquals(ExitSource.VPN_PROXY, sent[sent.lastIndex - 1].source)
        assertEquals(ExitSource.PROXY, sent[1].source)
        assertEquals(updates[1], cell.copy(proxy = ExitProxy("first.invalid", 8080, null, emptyList())))
        refresh.stop()
    }

    @Test fun lateVpnReleaseAndProxyChangeNeverShowAnObsoleteExit() = runTest {
        val memory = ExitRefresh.Memory<Int>()
        memory.lastSigmaVpn = tunnel.handle
        var path = tunnel.copy(owner = ExitNetwork.Owner.LEGACY)
        val states = mutableListOf<ExitRefresh.State<Int>>()
        var calls = 0
        val refresh = ExitRefresh(this, { true }, {
            path.check(false, false, false, null, 0, memory.lastSigmaVpn)
        }, {
            val id = ++calls
            delay(900)
            id
        }, memory, states::add)
        refresh.start()
        refresh.serviceChanged(false)
        advanceTimeBy(1500)
        assertEquals(0, calls)
        path = path.copy(handle = 10)
        refresh.networkChanged()
        advanceTimeBy(1000)
        assertEquals(1, calls)
        path = path.copy(proxy = ExitProxy("test.invalid", 3128, null, emptyList()))
        refresh.networkChanged()
        advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(listOf(ExitRefresh.State.Success(2)),
            states.filterIsInstance<ExitRefresh.State.Success<Int>>())
        assertEquals(ExitSource.VPN_PROXY, memory.last!!.first.source)
        refresh.stop()
    }
}

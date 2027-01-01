package com.github.kr328.clash.service

import android.os.Bundle
import android.os.Looper
import com.github.kr328.clash.service.model.RequestWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class RequestWindowTest {
    private var frames = 0
    private var owners = 0
    private var ready = true
    private var uptime = 10L
    private var frame = sample(1)

    private fun sample(key: Int, bytes: Long = 50L, total: Int = 1): String =
        """{"total":$total,"rows":[{"id":"$key","net":"tcp","host":"sample.example","up":$bytes,"down":90,"start":1700000000000,"route":"direct"}]}"""

    private fun monitor() = RequestMonitor(
        CoroutineScope(SupervisorJob() + Dispatchers.Main),
        { uptime }, { 1700000000000L + uptime }, { ready }, { frames++; frame },
        { owners++; 10101 }
    )
    private fun advance(ms: Long) {
        uptime += ms
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    }
    private val Bundle.token get() = getString("session")!!
    private fun Bundle.rows(key: String) = getStringArrayList(key)!!.map { JSONObject(it) }

    @Test fun passiveReadsHaveNoTickerAndOnlyConfirmedLossBecomesHistory() {
        val m = monitor()
        val start = m.request("read", null, 0)!!
        assertEquals(10101, start.rows("live").single().getInt("uid"))
        advance(1000)
        assertEquals(1, frames)
        frame = sample(1, 250)
        val next = m.request("read", start.token, 0)!!
        assertEquals(200, next.rows("live").single().getInt("upRate"))
        assertEquals(1, owners)
        frame = sample(2, total = 130)
        assertTrue(m.request("read", start.token, 0)!!.rows("ended").isEmpty())
        frame = "invalid"
        assertTrue(m.request("read", start.token, 0)!!.getBoolean("failed"))
        frame = sample(3)
        val end = m.request("read", start.token, 0)!!
        assertEquals("2", end.rows("ended").single().getString("id"))
        assertTrue(m.request("read", start.token, 1)!!.rows("ended").isEmpty())
        m.request("leave", start.token, 0)
        val clean = m.request("read", null, 0)!!
        assertNotEquals(start.token, clean.token)
        assertTrue(clean.rows("ended").isEmpty())
        m.dispose()
    }

    @Test fun onlyAMatchingPassiveLeaveCancelsTheDeathFallback() {
        val parent = SupervisorJob()
        val m = RequestMonitor(
            CoroutineScope(parent + Dispatchers.Main),
            { uptime }, { 1700000000000L + uptime }, { ready }, { frames++; frame }, { -1 }
        )
        try {
            val first = m.request("read", null, 0)!!
            advance(0)
            val expiry = parent.children.single()
            m.request("leave", "stale", 0)
            assertTrue(expiry.isActive)

            m.request("leave", first.token, 0)
            advance(0)
            assertTrue(expiry.isCancelled)
            assertFalse(parent.children.any())
            assertEquals(1, frames)

            val second = m.request("read", null, 0)!!
            assertNotEquals(first.token, second.token)
            advance(0)
            m.request("leave", first.token, 0)
            advance(14_999)
            assertTrue(parent.children.single().isActive)
            advance(1)
            assertFalse(parent.children.any())
            assertEquals(2, frames)
            assertNotEquals(second.token, m.request("read", null, 0)!!.token)
        } finally {
            m.dispose()
        }
    }

    @Test fun optInSurvivesLeaveButStopsAndRejectsStaleCommands() {
        val m = monitor()
        val start = m.request("read", null, 0)!!
        val record = m.request("record", start.token, 0)!!
        assertNotEquals(start.token, record.token)
        m.request("leave", record.token, 0)
        frame = sample(2)
        advance(510)
        val back = m.request("clear", start.token, 0)!!
        assertEquals(record.token, back.token)
        assertEquals("1", back.rows("ended").single().getString("id"))
        assertEquals(3, frames) // initial, record, one background tick (no second reader)
        val frozen = m.request("stop", record.token, 0)!!
        assertTrue(frozen.getBoolean("frozen"))
        advance(1500)
        assertEquals(3, frames)
        val cleared = m.request("clear", record.token, 0)!!
        assertTrue(cleared.rows("ended").isEmpty())
        assertNotEquals(record.token, cleared.token)
        m.dispose()
    }

    @Test fun serviceUnavailableTimeoutAndShutdownDoNotReadOrMixSessions() {
        val m = monitor()
        ready = false
        val s = m.request("read", null, 0)!!
        m.request("record", s.token, 0)
        assertEquals(0, frames)
        ready = true
        val recording = m.request("record", s.token, 0)!!
        uptime += RequestMonitor.LIMIT
        advance(500)
        assertTrue(m.request("read", recording.token, 0)!!.getBoolean("frozen"))
        assertEquals(1, frames)
        m.request("record", recording.token, 0)
        m.dispose()
        advance(2000)
        assertNull(m.request("read", recording.token, 0))
        assertEquals(2, frames)
        val fresh = monitor()
        val now = fresh.request("read", recording.token, 1000)!!
        assertNotEquals(recording.token, now.token)
        assertTrue(now.rows("ended").isEmpty())
        fresh.dispose()
    }

    @Test fun historyAndBinderPagesAreBoundedAndNoDeniedOwnerIsInvented() {
        val w = RequestWindow("window", { frame }, { throw SecurityException() })
        for (i in 0..1200) {
            frame = sample(i)
            w.sample(i * 500L, i * 500L)
        }
        var cursor = 0L
        val ids = mutableSetOf<String>()
        var pages = 0
        do {
            val page = w.page("window", cursor, pages++ > 0, uptime)
            assertTrue(page.getBoolean("partial"))
            val rows = page.rows("ended")
            assertTrue(rows.isNotEmpty())
            assertTrue(rows.none { it.has("uid") })
            rows.mapTo(ids) { it.getString("id") }
            cursor = page.getLong("cursor")
        } while (page.getBoolean("more"))
        assertTrue(pages > 1)
        assertEquals(RequestWindow.HISTORY, ids.size)
        assertEquals(1200L, cursor)
        // The bounded deque has wrapped. The last two rows and a one-row append
        // must be read relative to its logical head, not its backing array.
        assertEquals(listOf("1198", "1199"), w.page("window", 1198, true, uptime)
            .rows("ended").map { it.getString("id") })
        frame = sample(1201)
        w.sample(600_500, 600_500)
        val incremental = w.page("window", cursor, true, uptime)
        assertTrue(incremental.rows("live").isEmpty())
        assertEquals("1200", incremental.rows("ended").single().getString("id"))
        assertFalse(incremental.getBoolean("more"))
        assertEquals(1201L, incremental.getLong("cursor"))
        assertEquals("177", w.page("window", 0, true, uptime).rows("ended").first().getString("id"))
    }

    @Test fun failedFrameKeepsPreviousRowsAndRatesOnlyUseValidConsecutiveCounters() {
        val w = RequestWindow("session", { frame }, { -1 })
        fun live(t: Long, value: String): JSONObject {
            frame = value
            w.sample(t, t)
            return w.page("session", 0, false, t).rows("live").single()
        }
        assertFalse(live(0, sample(7, 100)).has("upRate"))
        val good = live(500, sample(7, 200))
        assertEquals(200, good.getInt("upRate"))
        assertEquals(0, good.getInt("downRate"))
        val bad = """{"total":2,"rows":[{"id":"8","start":0,"route":"proxy"},{}]}"""
        assertEquals(good.toString(), live(1000, bad).toString())
        assertTrue(w.failure)
        assertFalse(live(1500, sample(7, 250)).has("upRate"))
        val reset = live(2000, sample(7, 5).replace("\"down\":90", "\"down\":130"))
        assertFalse(reset.has("upRate"))
        assertEquals(80, reset.getInt("downRate"))
        assertFalse(live(5001, sample(7, 6)).has("upRate"))
        assertTrue(w.page("session", 0, false, 5001).rows("ended").isEmpty())
    }

    @Test fun immutableFirstClassificationSurvivesPartialAndLateReads() {
        val w = RequestWindow("sample", { frame }, { -1 })
        fun read(t: Long, value: String) : Bundle {
            frame = value
            w.sample(t, t)
            return w.page("sample", 0, false, t)
        }
        for ((i, pair) in listOf("direct" to "proxy", "proxy" to "direct", "unknown" to "direct").withIndex()) {
            val key = i + 1
            val initial = sample(key).replace("direct", pair.first)
            val changed = sample(key).replace("direct", pair.second)
            read(1, initial)
            assertEquals(pair.first, read(2, changed).rows("live").single().getString("route"))
            assertTrue(read(3, "null").getBoolean("failed"))
            assertTrue(read(4, sample(88, total = 200)).getBoolean("partial"))
            assertEquals(pair.first, read(5, changed).rows("live").single().getString("route"))
            val end = read(6, """{"total":0,"rows":[]}""")
            assertEquals(pair.first, end.rows("ended").last().getString("route"))
        }
    }

    @Test fun lookupBudgetPrioritizesNewIdsAndDoesNotKeepRetryingOrSerializeAttempts() {
        val attempts = mutableMapOf<String, Int>()
        val w = RequestWindow("x", { frame }) { id ->
            val count = (attempts[id] ?: 0) + 1
            attempts[id] = count
            if (id == "1" && count == 2) 10101 else -1
        }
        val rows = (1..21).map { i ->
            JSONObject(sample(i)).getJSONArray("rows").getJSONObject(0).apply {
                if (i == 1) put("process", "com.example.reader:worker")
                if (i == 20) put("uid", 0xffffffffL)
                if (i == 21) put("uid", 10021)
            }
        }
        frame = JSONObject().put("total", 21).put("rows", org.json.JSONArray(rows)).toString()
        fun read(t: Long): List<JSONObject> {
            w.sample(t, 1700000000000L + t)
            return w.page("x", 0, false, t).rows("live")
        }
        assertFalse(read(0).first().has("uid"))
        assertEquals(16, attempts.size)
        read(80)
        assertEquals(20, attempts.size)
        assertTrue(attempts.values.all { it == 1 })
        val live = read(500)
        assertEquals(10101, live.first().getInt("uid"))
        assertEquals(10021, live.last().getInt("uid"))
        assertFalse(attempts.containsKey("21"))
        assertTrue(live.none { it.has("tried") || it.has("attempts") })
        repeat(5) { assertEquals(10101, read(1000L + it * 500).first().getInt("uid")) }
        assertTrue(attempts.values.all { it == 2 })
    }

    @Test fun oldMissingAndClosedSocketsAreNotRetried() {
        val w = RequestWindow("x", { frame }) { owners++; -1 }
        val start = 1700000000000L
        w.sample(0, start)
        w.sample(4000, start + 4000)
        assertEquals(1, owners)
        frame = sample(2).replace("tcp", "udp")
        w.sample(4100, start + 4100)
        assertEquals(1, owners)
        frame = sample(3)
        w.sample(4200, start + 4200)
        frame = """{"total":0,"rows":[]}"""
        w.sample(4700, start + 4700)
        assertEquals(2, owners)
        assertTrue(w.page("x", 0, false, 4700).rows("ended").none { it.has("uid") })
    }

    @Test fun ownerObservationRequiresVpnAndEndsOnLeaveExpiryOrServiceShutdown() {
        var vpn = false
        val switches = mutableListOf<Boolean>()
        val m = RequestMonitor(
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
            { uptime }, { 1700000000000L + uptime }, { ready }, { frame },
            { owners++; 10101 }, { vpn }, { switches.add(it) },
        )
        val start = m.request("read", null, 0)!!
        assertTrue(switches.isEmpty())
        assertEquals(0, owners)
        vpn = true
        m.request("read", start.token, 0)
        assertEquals(1, owners)
        m.request("leave", start.token, 0)
        assertEquals(listOf(true, false), switches)
        val live = m.request("read", null, 0)!!
        val record = m.request("record", live.token, 0)!!
        m.request("leave", record.token, 0)
        assertTrue(switches.last())
        uptime += RequestMonitor.LIMIT
        advance(500)
        assertFalse(switches.last())
        m.request("clear", record.token, 0)
        assertTrue(switches.last())
        advance(15_001)
        assertFalse(switches.last())
        m.request("read", null, 0)
        assertTrue(switches.last())
        m.dispose()
        assertFalse(switches.last())
        assertNull(m.request("read", null, 0))
    }
}

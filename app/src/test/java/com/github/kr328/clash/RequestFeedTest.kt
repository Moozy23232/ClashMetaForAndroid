package com.github.kr328.clash

import android.app.Application
import android.os.Bundle
import com.github.kr328.clash.design.ObservedConnection.Route
import com.github.kr328.clash.design.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35])
class RequestFeedTest {
    private fun row(id: Int, type: String) =
        """{"id":"$id","net":"tcp","start":7000,"seen":11000,"host":"cdn.example","port":443,"up":123,"down":7654,"route":"$type","path":["Node","Group"],"rule":"RuleSet","payload":"Media"}"""

    private fun page(id: String, cursor: Long, vararg ended: String) = Bundle().apply {
        putString("session", id)
        putBoolean("ready", true)
        putStringArrayList("live", arrayListOf(row(3, "proxy")))
        putStringArrayList("ended", arrayListOf(*ended))
        putLong("cursor", cursor)
        putInt("total", 1)
    }

    @Test fun incrementalHistoryIsNotReplayedAcrossSessions() {
        val calls = mutableListOf<String>()
        val feed = RequestFeed(RuntimeEnvironment.getApplication()) { action, extras ->
            calls.add(action)
            when (calls.size) {
                1 -> page("a", 1L, row(1, "direct")).apply { putBoolean("more", true) }
                2 -> {
                    assertEquals(1L, extras.getLong("cursor"))
                    assertEquals("a", extras.getString("session"))
                    page("a", 2L, row(2, "special"))
                }
                3 -> page("a", 2L)
                4 -> page("b", 0L)
                else -> null
            }
        }
        val state = feed.read("read")
        assertEquals(listOf("read", "more"), calls)
        assertEquals(listOf(Route.DIRECT, Route.UNKNOWN), state.ended.map { it.route })
        assertEquals(Route.PROXY, state.active.single().route)
        assertEquals("Media", state.active.single().payload)
        assertEquals(2, feed.read("read").ended.size)
        assertTrue(feed.read("read").ended.isEmpty())
        assertEquals(R.string.requests_offline, feed.read("read").error)
    }

    @Test fun deniedMalformedAndInterruptedResponsesNeverPresentAnOldResult() {
        var n = 0
        val feed = RequestFeed(RuntimeEnvironment.getApplication()) { _, _ ->
            when (++n) {
                1 -> throw SecurityException("denied")
                2 -> page("x", 1L, "broken")
                3 -> page("x", 1L, row(1, "direct")).apply { putBoolean("more", true) }
                else -> page("new", 0L)
            }
        }
        repeat(3) {
            val result = feed.read("read")
            assertEquals(R.string.requests_error, result.error)
            assertTrue(result.active.isEmpty() && result.ended.isEmpty())
        }
        assertEquals("new", feed.read("read").session)
    }
}

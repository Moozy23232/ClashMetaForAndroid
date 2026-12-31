package com.github.kr328.clash

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import com.github.kr328.clash.design.ObservedConnection.Route
import com.github.kr328.clash.design.R
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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

    @Test fun closedHistoryIsReusedOnlyForTheSameContinuousSnapshot() {
        var pageNumber = 0
        val feed = RequestFeed(RuntimeEnvironment.getApplication()) { _, _ ->
            when (++pageNumber) {
                1 -> page("a", 2, row(1, "direct"), row(2, "proxy"))
                2 -> page("a", 2)
                3 -> page("a", 3, row(3, "direct").replace("7000", "9000"))
                4 -> page("a", 60, row(4, "proxy"))
                5 -> page("b", 60, row(5, "direct"))
                6 -> page("b", 0)
                else -> null
            }
        }
        val initial = feed.read("read").ended
        assertSame(initial, feed.read("read").ended)
        val next = feed.read("read").ended
        assertEquals(listOf("3", "1", "2"), next.map { it.id })
        assertEquals(listOf("1", "2"), initial.map { it.id })
        assertEquals("4", feed.read("read").ended.single().id)
        assertEquals("5", feed.read("read").ended.single().id)
        assertTrue(feed.read("clear").ended.isEmpty())
        assertEquals(6, pageNumber)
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

    private fun install(pkg: String, uid: Int, label: String, shared: String? = null) {
        val pm = RuntimeEnvironment.getApplication().packageManager
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = pkg
            sharedUserId = shared
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                this.uid = uid
                nonLocalizedLabel = label
                icon = android.R.drawable.ic_menu_view
            }
        })
    }

    private fun identify(uid: Int, process: String) = RequestFeed(RuntimeEnvironment.getApplication()) { _, _ ->
        page("test", 0).apply {
            val entry = JSONObject(row(3, "proxy")).put("uid", uid).put("process", process)
            putStringArrayList("live", arrayListOf(entry.toString()))
        }
    }.read("read").active.single()

    @Test fun uniqueOwnerProcessOnlyAndHiddenPackageListUseConfirmedEvidence() {
        val name = "com.example.reader"
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        install(name, 10101, "Reader")
        pm.setPackagesForUid(10101, name)
        val result = identify(10101, "")
        assertEquals("Reader", result.app)
        assertNotNull(result.icon)
        assertEquals(name, result.process)
        assertEquals("Reader", identify(0, name + ":worker").app)
        pm.setPackagesForUid(10101)
        assertEquals("Reader", identify(10101, name + ":worker").app)
        assertTrue(identify(10102, name).app.isBlank())
        assertTrue(identify(0, "").app.isBlank())
    }

    @Test fun sharedUidCannotBeResolvedByPositionOrSharedAlias() {
        val a = "com.example.shared"
        val b = "com.example.peer"
        install(a, 10104, "Shared", a)
        install(b, 10104, "Peer", a)
        shadowOf(RuntimeEnvironment.getApplication().packageManager).setPackagesForUid(10104, b, a)
        assertTrue(identify(10104, "").app.isBlank())
        assertTrue(identify(10104, a).app.isBlank())
        assertTrue(identify(0, a).app.isBlank())
        assertEquals("Peer", identify(10104, b + ":sync").app)
        assertTrue(identify(10104, "com.example.other").app.isBlank())
    }

    @Test fun protocolNormalizationHandlesTcpUdpAndOtherValues() {
        val pkg = "com.example.net"
        install(pkg, 10105, "Net")
        shadowOf(RuntimeEnvironment.getApplication().packageManager).setPackagesForUid(10105, pkg)
        val rows = listOf("tcp", "UDP", "icmp").mapIndexed { idx, net ->
            JSONObject(row(idx + 1, "proxy"))
                .put("net", net)
                .put("uid", 10105)
                .put("process", pkg)
                .toString()
        }
        val feed = RequestFeed(RuntimeEnvironment.getApplication()) { _, _ ->
            page("nets", 0).apply { putStringArrayList("live", ArrayList(rows)) }
        }
        val active = feed.read("read").active
        assertEquals(listOf("TCP", "UDP", "ICMP"), active.map { it.network })
        assertTrue(active.all { it.app == "Net" })
    }
}

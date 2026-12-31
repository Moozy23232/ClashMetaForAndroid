package com.github.kr328.clash.service.model

import android.os.Bundle
import org.json.JSONObject

/**
 * Only the VPN process retains samples. The tracker has no Leave subscription, so an
 * ended row is the last observation of an ID missing from a subsequent complete sample.
 * The bytes and timestamp never pretend to be a final count or an exact disconnect time.
 */
internal class RequestWindow(
    val id: String,
    private val read: () -> String,
    private val owner: (String) -> Int,
) {
    private var active = linkedMapOf<String, JSONObject>()
    // The same active ID may briefly leave a truncated window. Keep its first
    // observation across gaps, never reinterpret it using a new same-named adapter.
    private data class First(
        val start: Long, val route: String, var uid: Int = 0, var attempts: Int = 0,
        var attemptedAt: Long = 0,
    )
    private val firstRoutes = LinkedHashMap<String, First>()
    private val ended = ArrayDeque<String>()
    private var serial = 0L
    private var count = 0
    private var partial = false
    var failure = false
        private set
    var sampledAt = -1L
        private set
    var deadline = 0L
    var frozen = false

    // Try new live IDs first, then at most one retry for a young connection
    // present in two consecutive frames. Never query a closed/history row.
    private fun resolveOwners(rows: Map<String, JSONObject>, time: Long, wall: Long, enabled: Boolean) {
        val pending = Array(2) { mutableListOf<String>() }
        for ((key, row) in rows) {
            val start = row.getLong("start")
            val previous = active[key]?.takeIf { it.getLong("start") == start }
            val first = firstRoutes[key]?.takeIf { it.start == start }
                ?: First(start, previous?.getString("route") ?: row.getString("route"),
                    previous?.optInt("uid") ?: 0).also { firstRoutes[key] = it }
            row.put("route", first.route)
            val uid = row.optLong("uid")
            if (uid in 1L..Int.MAX_VALUE.toLong()) first.uid = uid.toInt()
            if (first.uid > 0) {
                row.put("uid", first.uid)
                continue
            }
            row.remove("uid")
            if (!enabled) continue
            val young = wall - start in 0..3000L
            // An idle UDP tracker can outlive the originating socket.
            if (!young && row.optString("net").equals("udp", true)) continue
            when (first.attempts) {
                0 -> pending[0].add(key)
                1 -> if (young && previous != null && !failure && time - first.attemptedAt >= 250) pending[1].add(key)
            }
        }
        var budget = 16
        for (queue in pending) for (key in queue) {
            if (budget-- <= 0) return
            val first = firstRoutes.getValue(key)
            first.attempts++
            first.attemptedAt = time
            val result = runCatching { owner(key) }.getOrDefault(-1)
            if (result > 0) {
                first.uid = result
                rows.getValue(key).put("uid", result)
            }
        }
    }

    private fun JSONObject.addRate(previous: JSONObject, elapsed: Long, bytes: String, rate: String) {
        val delta = getLong(bytes) - previous.getLong(bytes)
        if (delta >= 0) put(rate, (delta * 1000.0 / elapsed).toLong())
    }

    fun sample(time: Long, wall: Long, lookupOwners: Boolean = true) {
        try {
            val frame = JSONObject(read())
            val rows = frame.getJSONArray("rows")
            val total = frame.getInt("total")
            require(total >= rows.length() && rows.length() <= 128)
            val next = linkedMapOf<String, JSONObject>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val key = row.getString("id")
                require(key.isNotEmpty() && key !in next)
                val started = row.getLong("start")
                val previous = active[key]?.takeIf { it.getLong("start") == started }
                row.getString("route")
                row.put("seen", wall)
                if (previous != null && time > sampledAt && time - sampledAt <= 3000 && !failure) {
                    row.addRate(previous, time - sampledAt, "up", "upRate")
                    row.addRate(previous, time - sampledAt, "down", "downRate")
                }
                next[key] = row
            }
            resolveOwners(next, time, wall, lookupOwners)
            // The native side returns the newest 128. Dropping out of this window does
            // not prove a connection ended. Miss a row instead of fabricating a close.
            if (total == next.size) {
                active.forEach { (key, old) ->
                    if (key !in next) {
                        if (ended.size >= HISTORY) ended.removeFirst()
                        ended.addLast(old.toString())
                        serial++
                    }
                }
            } else partial = true
            if (total == next.size) firstRoutes.keys.retainAll(next.keys)
            while (firstRoutes.size > HISTORY) firstRoutes.remove(firstRoutes.keys.first())
            // Publish the complete frame only after resolving against the previous one.
            active = next
            count = total
            sampledAt = time
            failure = false
        } catch (_: Exception) {
            failure = true // Neither a failed read nor a stopped service signifies individual closes.
        }
    }

    /** UTF-16 bounded pages, with an incremental cursor for already delivered history. */
    fun page(client: String?, after: Long, more: Boolean, now: Long): Bundle {
        val first = serial - ended.size
        var cursor = if (client == id && after in first..serial) after else first
        val live = arrayListOf<String>()
        val history = arrayListOf<String>()
        var chars = 0
        if (!more || client != id) {
            for (row in active.values) {
                val value = row.toString()
                if (chars + value.length > PAGE) { partial = true; break }
                live += value
                chars += value.length
            }
        }
        // Kotlin ArrayDeque indexes from the logical head, including after wraparound.
        while (cursor < serial) {
            val value = ended[(cursor - first).toInt()]
            if (chars + value.length > PAGE) break
            chars += value.length
            history += value
            cursor++
        }
        return Bundle().apply {
            putString("session", id)
            putLong("cursor", cursor)
            putBoolean("more", cursor < serial)
            putLong("until", deadline)
            putLong("elapsed", now)
            putBoolean("frozen", frozen)
            putBoolean("failed", failure)
            putBoolean("partial", partial || first > 0)
            putInt("total", count)
            putStringArrayList("live", live)
            putStringArrayList("ended", history)
        }
    }

    companion object {
        const val HISTORY = 1024
        private const val PAGE = 90_000
    }
}

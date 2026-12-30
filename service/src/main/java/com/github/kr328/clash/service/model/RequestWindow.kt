package com.github.kr328.clash.service.model

import android.os.Bundle
import org.json.JSONObject
import java.util.ArrayDeque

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
    private val active = linkedMapOf<String, JSONObject>()
    // The same active ID may briefly leave a truncated window. Keep its first
    // observation across gaps, never reinterpret it using a new same-named adapter.
    private data class First(val start: Long, val route: String)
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

    fun sample(time: Long, wall: Long) {
        try {
            val frame = JSONObject(read())
            val rows = frame.getJSONArray("rows")
            val total = frame.getInt("total")
            require(total >= rows.length() && rows.length() <= 128)
            val next = linkedMapOf<String, JSONObject>()
            var ownerBudget = 16
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val key = row.getString("id")
                require(key.isNotEmpty() && key !in next)
                val started = row.getLong("start")
                val previous = active[key]?.takeIf { it.getLong("start") == started }
                val first = firstRoutes[key]?.takeIf { it.start == started }
                if (first != null) row.put("route", first.route)
                else if (previous != null) row.put("route", previous.getString("route"))
                row.getString("route")
                val uid = row.optLong("uid")
                if (uid <= 0 || uid > Int.MAX_VALUE) {
                    row.remove("uid")
                    if (previous?.has("uid") == true) row.put("uid", previous.getInt("uid"))
                    else if (previous?.optBoolean("tried") == true) row.put("tried", true)
                    else if (row.optString("process").isBlank() && ownerBudget > 0) {
                        // No app enumeration, DNS, or raw socket addresses in the IPC response.
                        ownerBudget--
                        row.put("tried", true)
                        val result = runCatching { owner(key) }.getOrDefault(-1)
                        if (result > 0) row.put("uid", result)
                    }
                }
                row.put("seen", wall)
                if (previous != null && time > sampledAt && time - sampledAt <= 3000 && !failure) {
                    for (field in listOf("up", "down")) {
                        val delta = row.getLong(field) - previous.getLong(field)
                        if (delta >= 0) row.put(field + "Rate", (delta * 1000.0 / (time - sampledAt)).toLong())
                    }
                }
                next[key] = row
            }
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
            for ((key, row) in next) {
                firstRoutes[key] = First(row.getLong("start"), row.getString("route"))
            }
            if (total == next.size) firstRoutes.keys.retainAll(next.keys)
            while (firstRoutes.size > HISTORY) firstRoutes.remove(firstRoutes.keys.first())
            active.clear()
            active.putAll(next)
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
        if (cursor < serial) {
            val skip = (cursor - first).toInt()
            val iterator = ended.iterator()
            repeat(skip) { iterator.next() }
            while (iterator.hasNext()) {
                val value = iterator.next()
                if (chars + value.length > PAGE) break
                chars += value.length
                history += value
                cursor++
            }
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

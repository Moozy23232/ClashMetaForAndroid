package com.github.kr328.clash.util

import java.security.MessageDigest
import org.json.JSONObject
import org.json.JSONTokener

/** One checked index contains the unchanged v1 manifest plus an optional, bounded journal. */
internal object AlphaHistory {
    data class Entry(val sequence: Long, val commit: String, val title: String)
    data class Changes(val entries: List<Entry>, val partial: Boolean)

    fun since(history: List<Entry>, installed: AlphaUpdates.Installed): Changes {
        val anchor = history.firstOrNull { it.sequence == installed.sequence }
        if (anchor != null && anchor.commit != installed.commit) return Changes(emptyList(), true)
        val pending = history.filter { it.sequence > installed.sequence }
        var last = installed.sequence
        var commit = installed.commit
        var partial = false
        val changes = ArrayList<Entry>()
        for (entry in pending) {
            if (entry.sequence != last + 1) partial = true
            if (commit != entry.commit) {
                if (entry.title.isBlank()) partial = true else changes += entry
            }
            last = entry.sequence
            commit = entry.commit
        }
        return Changes(changes, partial)
    }

    fun parse(text: String): AlphaUpdates.Manifest {
        // Reject pathological nesting before entering Android's recursive JSON parser.
        require(text.length in 1..AlphaUpdates.MAX_JSON && '\u0000' !in text &&
            text.count { it == '{' || it == '[' } <= 96)
        val reader = JSONTokener(text)
        val doc = reader.nextValue() as JSONObject
        require(reader.nextClean() == '\u0000')
        if (doc.get("schema") == 1) return AlphaUpdates.parse(text)
        require(doc.get("schema") == 2)
        val manifest = AlphaUpdates.parse(doc.getJSONObject("manifest").toString())
        // Corrupt/missing prose must never change the APK, its digest or the ordering decision.
        return try {
            manifest.copy(history = verify(doc, manifest))
        } catch (_: Exception) {
            manifest
        }
    }

    private fun verify(doc: JSONObject, manifest: AlphaUpdates.Manifest): List<Entry> {
        val rows = doc.getJSONArray("history")
        require(rows.length() in 1..32)
        val result = ArrayList<Entry>(rows.length())
        val digest = MessageDigest.getInstance("SHA-256")
        var last = 0L
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val number = row.get("sequence")
            require(row.length() == 3 && (number is Int || number is Long))
            val sequence = (number as Number).toLong()
            val commit = row.get("commit") as String
            val title = row.get("title") as String
            require(sequence > last && sequence <= manifest.sequence && AlphaUpdates.validCommit(commit))
            require(title.toByteArray().size <= 240 && title.none {
                it.isISOControl() || it.category == CharCategory.FORMAT
            })
            digest.update("$sequence $commit $title\n".toByteArray())
            result.add(Entry(sequence, commit, title))
            last = sequence
        }
        require(last == manifest.sequence && result.last().commit == manifest.commit)
        val expected = doc.get("historySha256") as String
        val hex = "0123456789abcdef"
        require(expected.length == 64 && digest.digest().withIndex().all { (i, b) ->
            expected[2 * i] == hex[b.toInt() ushr 4 and 15] && expected[2 * i + 1] == hex[b.toInt() and 15]
        })
        return result
    }
}

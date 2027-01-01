package com.github.kr328.clash.util

import java.security.MessageDigest
import org.json.JSONObject
import org.json.JSONTokener

/** One checked index contains the unchanged v1 manifest plus an optional, bounded journal. */
internal object AlphaHistory {
    data class Entry(
        val sequence: Long,
        val commit: String,
        val title: String,
        val zh: String? = null,
        val en: String? = null,
    )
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
        checkDigest(digest, doc.get("historySha256") as String)
        // An older publisher omits translations. A corrupt translation bundle must not
        // invalidate the verified source titles, boundaries, or the nested v1 manifest.
        if (!doc.has("localized")) return result
        return try {
            localized(doc, result)
        } catch (_: Exception) {
            result
        }
    }

    private fun localized(doc: JSONObject, history: List<Entry>): List<Entry> {
        val notes = doc.getJSONArray("localized")
        require(notes.length() in 1..history.size)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update((doc.getString("historySha256") + "\n").toByteArray())
        val result = history.toMutableList()
        var next = 0
        for (i in 0 until notes.length()) {
            val note = notes.getJSONObject(i)
            val number = note.get("sequence")
            require(note.length() == 3 && (number is Int || number is Long))
            val sequence = (number as Number).toLong()
            while (next < result.size && result[next].sequence < sequence) next++
            require(next < result.size && result[next].sequence == sequence && result[next].title.isNotBlank())
            val zh = translation(note.get("zh") as String)
            val en = translation(note.get("en") as String)
            digest.update("$sequence\t$zh\t$en\n".toByteArray())
            result[next] = result[next].copy(zh = zh, en = en)
            next++
        }
        checkDigest(digest, doc.get("localizedSha256") as String)
        return result
    }

    private fun translation(value: String): String {
        require(value.isNotBlank() && value.toByteArray().size <= 240 &&
            "://" !in value && '@' !in value && '\uFFFD' !in value &&
            value.none { it.isISOControl() || it.category == CharCategory.FORMAT })
        return value
    }

    private fun checkDigest(digest: MessageDigest, expected: String) {
        val hex = "0123456789abcdef"
        require(expected.length == 64 && digest.digest().withIndex().all { (i, b) ->
            expected[2 * i] == hex[b.toInt() ushr 4 and 15] && expected[2 * i + 1] == hex[b.toInt() and 15]
        })
    }
}

package com.github.kr328.clash.util

import org.json.JSONObject

/** All Alpha APKs share a version code. Only the commit graph orders their builds. */
internal object AlphaUpdates {
    const val REPO = "Moozy23232/ClashMetaForAndroid"
    const val TAG = "Prerelease-alpha"
    const val API = "https://api.github.com/repos/$REPO"
    const val WEB = "https://github.com/$REPO"
    private val sha = Regex("[a-f0-9]{40}")
    private val apk = Regex("""cmfa-[\w.]+-alpha-(arm64-v8a|armeabi-v7a|x86_64|x86|universal)-release\.apk""")
    private val releaseCommit = Regex("""<a\s+[^>]*data-hovercard-type="commit"[^>]*href="/$REPO/commit/([0-9a-f]{40})"""")

    fun validCommit(value: String): Boolean = sha.matches(value) && value.any { it != '0' }

    fun parseRef(json: JSONObject): String? {
        if (json.optString("ref") != "refs/tags/$TAG") return null
        val target = json.optJSONObject("object") ?: return null
        if (target.optString("type") != "commit") return null
        return target.optString("sha").takeIf(::validCommit)
    }

    fun parseReleasePage(html: String): String? = releaseCommit.findAll(html)
        .map { it.groupValues[1] }.distinct().singleOrNull()?.takeIf(::validCommit)

    enum class Relation { CURRENT, NEWER, UNKNOWN }

    /** The compare response is for two immutable SHAs, with the installed commit as base. */
    fun compare(installed: String, published: String, fetch: () -> JSONObject?): Relation {
        if (!validCommit(installed) || !validCommit(published)) return Relation.UNKNOWN
        if (installed == published) return Relation.CURRENT
        val diff = fetch() ?: return Relation.UNKNOWN
        if (diff.optString("html_url") != "$WEB/compare/$installed...$published" ||
            diff.optJSONObject("base_commit")?.optString("sha") != installed
        ) return Relation.UNKNOWN
        val common = diff.optJSONObject("merge_base_commit")?.optString("sha")
        val ahead = diff.optInt("ahead_by", -1)
        val behind = diff.optInt("behind_by", -1)
        return when {
            diff.optString("status") == "ahead" && common == installed && ahead > 0 && behind == 0 ->
                Relation.NEWER
            diff.optString("status") == "behind" && common == published && behind > 0 && ahead == 0 ->
                Relation.CURRENT
            else -> Relation.UNKNOWN
        }
    }

    fun pickApk(names: List<String>, supported: List<String>): String? {
        val byAbi = names.mapNotNull { name ->
            apk.matchEntire(name)?.let { it.groupValues[1] to name }
        }.toMap()
        return supported.firstNotNullOfOrNull { byAbi[it] } ?: byAbi["universal"]
    }
}

/** Successful checks live for six hours. A failure can only suppress retries for 15 minutes. */
internal data class UpdateCache(
    val build: String,
    val checkedAt: Long,
    val available: Boolean,
    val failed: Boolean,
) {
    private val ttl get() = if (failed) 15 * 60_000L else 6 * 60 * 60_000L

    fun fresh(installed: String, now: Long): Boolean =
        build == installed && checkedAt > 0 && now >= checkedAt && now - checkedAt < ttl

    fun badgeUntil(installed: String, now: Long): Long =
        if (!failed && available && fresh(installed, now)) checkedAt + ttl else 0L
}

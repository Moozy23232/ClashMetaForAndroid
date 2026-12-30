package com.github.kr328.clash.util

import com.github.kr328.clash.util.AlphaUpdates.Relation
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AlphaUpdatesTest {
    private val installed = "a".repeat(40)
    private val published = "b".repeat(40)
    private fun diff(status: String, ahead: Int, behind: Int, common: String) = JSONObject()
        .put("html_url", "${AlphaUpdates.WEB}/compare/$installed...$published")
        .put("base_commit", JSONObject().put("sha", installed))
        .put("merge_base_commit", JSONObject().put("sha", common))
        .put("status", status).put("ahead_by", ahead).put("behind_by", behind)

    @Test fun identicalCommitIgnoresTimeAndAbi() {
        // Old behavior: even the same APK would pass this test after a slow upload.
        val built = 1_700_000_000_000L
        val uploaded = built + 10 * 60_000 + 1
        assertTrue(uploaded > built + 10 * 60_000)
        assertEquals(Relation.CURRENT, AlphaUpdates.compare(installed, installed) { error("no request") })
    }

    @Test fun onlyStrictDescendantsAreNewer() {
        fun relation(json: JSONObject) = AlphaUpdates.compare(installed, published) { json }
        assertEquals(Relation.NEWER, relation(diff("ahead", 1, 0, installed)))
        assertEquals(Relation.CURRENT, relation(diff("behind", 0, 10, published)))
        assertEquals(Relation.UNKNOWN, relation(diff("diverged", 2, 1, "d".repeat(40))))
        assertEquals(Relation.UNKNOWN, relation(diff("ahead", 1, 0, published)))
        assertEquals(Relation.UNKNOWN, relation(diff("ahead", 0, 0, installed)))
        assertEquals(Relation.UNKNOWN, relation(diff("ahead", 2, 0, installed).put("html_url", "wrong")))
    }

    @Test fun missingIdentityOrResponseNeverAdvertisesAnUpdate() {
        for (value in listOf("", "local", "abcdef1", "0".repeat(40))) {
            assertEquals(Relation.UNKNOWN, AlphaUpdates.compare(value, published) { error("no request") })
            assertEquals(Relation.UNKNOWN, AlphaUpdates.compare(installed, value) { error("no request") })
        }
        assertEquals(Relation.UNKNOWN, AlphaUpdates.compare(installed, published) { null })
        assertEquals(Relation.UNKNOWN, AlphaUpdates.compare(installed, published) { JSONObject() })
    }

    @Test fun acceptOnlyTheAlphaCommitRefOrUnambiguousPage() {
        val ref = JSONObject().put("ref", "refs/tags/Prerelease-alpha")
            .put("object", JSONObject().put("type", "commit").put("sha", published))
        assertEquals(published, AlphaUpdates.parseRef(ref))
        assertNull(AlphaUpdates.parseRef(ref.put("ref", "refs/heads/main")))
        assertNull(AlphaUpdates.parseRef(JSONObject().put("target_commitish", "main")))
        val link = """<a data-hovercard-type="commit" href="/${AlphaUpdates.REPO}/commit/$published">"""
        assertEquals(published, AlphaUpdates.parseReleasePage(link))
        assertNull(AlphaUpdates.parseReleasePage(link + link.replace(published, installed)))
    }

    @Test fun picksSupportedAlphaOrUniversalOnly() {
        fun name(abi: String) = "cmfa-2.11.39-alpha-$abi-release.apk"
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        val files = abis.map(::name) + name("universal")
        for (abi in abis) assertEquals(name(abi), AlphaUpdates.pickApk(files, listOf(abi)))
        assertEquals(name("universal"), AlphaUpdates.pickApk(files, listOf("other")))
        assertNull(AlphaUpdates.pickApk(listOf(name("x86_64")), listOf("x86")))
        assertNull(AlphaUpdates.pickApk(files.map { it.replace("alpha", "meta") }, abis))
    }

    @Test fun cacheExpiresAndIsBoundToTheInstalledBuild() {
        val cache = UpdateCache(installed, 10_000L, available = true, failed = false)
        val until = 10_000L + 6 * 60 * 60_000
        assertEquals(until, cache.badgeUntil(installed, until - 1))
        assertFalse(cache.fresh(installed, until))
        assertEquals(0L, cache.badgeUntil(installed, until))
        assertEquals(0L, cache.badgeUntil(published, 10_001L))
        assertFalse(cache.fresh(installed, 9_999L))
        assertEquals(0L, cache.copy(available = false).badgeUntil(installed, 10_001L))
    }

    @Test fun failureBacksOffBrieflyAndCannotShowABadge() {
        val cache = UpdateCache(installed, 10_000L, available = true, failed = true)
        assertEquals(0L, cache.badgeUntil(installed, 10_001L))
        assertTrue(cache.fresh(installed, 10_000L + 15 * 60_000 - 1))
        assertFalse(cache.fresh(installed, 10_000L + 15 * 60_000))
    }
}

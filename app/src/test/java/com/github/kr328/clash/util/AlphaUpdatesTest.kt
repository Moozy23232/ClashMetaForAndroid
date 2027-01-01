package com.github.kr328.clash.util

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlphaUpdatesTest {
    @get:Rule val temp = TemporaryFolder()
    private val installed = "a".repeat(40)
    private val published = "b".repeat(40)
    private val local = AlphaUpdates.Installed(installed, 100, 211039)
    private val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")
    private val apk = byteArrayOf(0x50, 0x4b, 3, 4, 5, 6, 7)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun index() = JSONObject().put("schema", 1).put("channel", "alpha")
        .put("applicationId", "com.github.metacubex.clash.alpha")
        .put("versionName", "2.11.39.Alpha").put("versionCode", 211039)
        .put("commit", published).put("sequence", 101).put("builtAt", "2026-01-01T00:00:00Z")
        .put("assets", JSONArray(abis.map {
            JSONObject().put("abi", it).put("name", "cmfa-2.11.39-alpha-$it-release.apk")
                .put("bytes", apk.size).put("sha256", hash(apk))
        }))

    private fun JSONObject.parse() = AlphaUpdates.parse(toString())
    private fun invalid(block: () -> Unit) {
        assertThrows(Exception::class.java) { block() }
    }

    @Test fun sequenceOrdersReleasesWithoutUploadTimesOrComparisonCalls() {
        val manifest = index().parse()
        assertTrue(manifest.newerThan(local))
        assertFalse(manifest.newerThan(local.copy(commit = published)))
        assertFalse(manifest.newerThan(local.copy(commit = published, sequence = 101)))
        assertFalse(manifest.newerThan(local.copy(sequence = 102)))
        assertFalse(index().put("sequence", 99).put("builtAt", "2099-12-31T23:59:59Z").parse().newerThan(local))
        assertTrue(index().put("builtAt", "2000-01-01T00:00:00Z").parse().newerThan(local))
        invalid { manifest.newerThan(local.copy(sequence = 101)) }
        invalid { manifest.newerThan(local.copy(code = 211040)) }
        invalid { manifest.newerThan(local.copy(sequence = 0)) }
        invalid { manifest.newerThan(local.copy(commit = "local")) }
        assertNotEquals(local.key, local.copy(sequence = 101).key)
        assertNotEquals(installed, local.key)
    }

    @Test fun rejectsUnknownChannelsBadIdentityAndPartialPublications() {
        for ((key, value) in listOf("schema" to 2, "channel" to "meta", "applicationId" to "other",
            "versionName" to "2.11.39.Meta", "commit" to installed.take(7), "commit" to "0".repeat(40),
            "sequence" to "101", "sequence" to 0, "sequence" to 1.5, "sequence" to 9007199254740992L,
            "versionCode" to -1, "versionCode" to 2100000001, "builtAt" to "2025-02-29T13:15:00Z",
            "builtAt" to "2025-02-01T13:15:00", "url" to "https://example.org/evil")) {
            invalid { index().put(key, value).parse() }
        }
        for (key in index().keySet()) invalid { index().apply { remove(key) }.parse() }
        invalid { index().apply { getJSONArray("assets").remove(4) }.parse() }
        invalid { index().apply { getJSONArray("assets").put(4, getJSONArray("assets").get(0)) }.parse() }
        invalid { AlphaUpdates.parse(index().toString() + " trailing") }
        invalid { AlphaUpdates.parse("[".repeat(15000)) }
        invalid { AlphaUpdates.parse(index().toString() + " ".repeat(AlphaUpdates.MAX_JSON)) }
    }

    @Test fun everyFileMustMatchItsAbiVersionAndDigestEvenWhenUnselected() {
        for ((key, value) in listOf("abi" to "mips", "name" to "../cmfa-2.11.39-alpha-x86-release.apk",
            "name" to "cmfa-2.11.39-alpha-arm64-v8a-release.apk",
            "name" to "cmfa-2.11.40-alpha-x86-release.apk", "name" to "cmfa-2.11.39-meta-x86-release.apk",
            "bytes" to 0, "bytes" to 536870913, "bytes" to false, "sha256" to "0".repeat(64),
            "sha256" to "x".repeat(64), "url" to "https://example.org/other")) {
            invalid { index().apply { getJSONArray("assets").getJSONObject(3).put(key, value) }.parse() }
        }
        assertEquals(abis.toSet(), index().parse().assets.keys)
    }

    @Test fun usesTheInstalledArchitectureInsteadOfTheDevicesFirstAbi() {
        fun split(entries: List<String>, device: List<String> = abis): String {
            val file = temp.newFile()
            ZipOutputStream(file.outputStream()).use { zip ->
                entries.forEach { zip.putNextEntry(ZipEntry("lib/$it/libtest.so")) }
            }
            return AlphaUpdates.installedAbi(file.path, device)
        }
        for (abi in abis.dropLast(1)) assertEquals(abi, split(listOf(abi)))
        assertEquals("universal", split(abis.dropLast(1), listOf("arm64-v8a")))
        invalid { split(listOf("x86"), listOf("arm64-v8a")) }
        invalid { split(emptyList()) }
    }

    private val requests = mutableListOf<URL>()
    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/" +
        "1517448572/01234567-89ab-cdef-89ab-0123456789ab?sig=test"

    private fun client(
        body: ByteArray = index().toString().toByteArray(),
        status: Int = 200, headers: Map<String, String> = emptyMap(), redirect: String? = null,
    ) = AlphaReleaseClient { url ->
        requests += url
        val first = url.host == "github.com" && redirect != null
        object : HttpURLConnection(url) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getInputStream() = body.inputStream()
            override fun getResponseCode(): Int {
                assertFalse(instanceFollowRedirects)
                assertFalse(useCaches)
                return if (first) 302 else status
            }
            override fun getHeaderField(name: String) =
                if (first && name == "Location") redirect else headers[name]
        }
    }

    @Test fun oneStaticRequestAndOnlyOfficialAssetRedirects() {
        assertTrue(client().manifest().newerThan(local))
        assertEquals(listOf(AlphaUpdates.DOWNLOAD + "alpha-update-v2.json"), requests.map { it.toString() })
        requests.clear()
        assertEquals(published, client(redirect = cdn).manifest().commit)
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), requests.map { it.host })
        for (url in listOf(cdn.replace("https:", "http:"), cdn.replace("https://", "https://user@"),
            cdn.replace("1517448572", "999"), cdn.replace(".com/", ".com:8443/"),
            cdn.replace(".com/", ".com.example.org/"), cdn + "#fragment", "//example.org",
            "https://github.com/elsewhere", "https://api.github.com/repos/owner/repo", cdn.replace("/151", "/../151"))) {
            requests.clear()
            invalid { client(redirect = url).manifest() }
            assertEquals(1, requests.size)
        }
    }

    @Test fun missingOversizeAndTruncatedManifestNeverOfferAnUpdate() {
        assertThrows(AlphaReleaseClient.MissingAsset::class.java) { client(status = 404).manifest() }
        invalid { client(status = 206).manifest() }
        invalid { client(headers = mapOf("Content-Length" to "999999")).manifest() }
        invalid { client(headers = mapOf("Content-Length" to "300")).manifest() }
        invalid { client(ByteArray(AlphaUpdates.MAX_JSON + 1)).manifest() }
        invalid { client(index().toString().dropLast(1).toByteArray()).manifest() }
    }

    @Test fun rateLimitedResponsesDoNotRetryOrFallBackToRest() {
        for (code in listOf(403, 429, 503)) {
            requests.clear()
            val now = System.currentTimeMillis()
            val error = assertThrows(AlphaReleaseClient.RateLimited::class.java) {
                client(status = code, headers = mapOf("Retry-After" to "3600")).manifest()
            }
            assertTrue(error.retryAt >= now + 3600_000)
            assertEquals(1, requests.size)
            assertEquals("github.com", requests.single().host)
        }
        assertEquals(3600_000L, client().retryAt("Thu, 01 Jan 1970 01:00:00 GMT", 1L))
        assertEquals(0L, client().retryAt("n/a", 1L))
        assertEquals(0L, client().retryAt("999999999999999999", 1L))
    }

    @Test fun downloadVerifiesBytesAndDigestAfterTagMovesAndCleansUpFailures() {
        val asset = index().parse().assets.getValue("x86")
        val dir = temp.newFolder()
        val progress = mutableListOf<Long>()
        val file = client(apk, redirect = cdn).download(asset, dir, { false }) { progress += it }
        assertEquals(asset.size, progress.last())
        assertArrayEquals(apk, file.readBytes())
        assertEquals(AlphaUpdates.DOWNLOAD + asset.name, requests.first().toString())
        val different = apk.copyOf().also { it[4]++ }
        for (bytes in listOf(apk + 1.toByte(), apk.copyOf(apk.size - 1), different)) {
            invalid { client(bytes).download(asset, dir, { false }) {} }
        }
        invalid { client(apk).download(asset, dir, { true }) {} }
        invalid { client(apk).download(asset.copy(name = "../bad.apk"), dir, { false }) {} }
        invalid { client(apk, status = 404).download(asset, dir, { false }) {} }
        invalid { client(apk, headers = mapOf("Content-Length" to "42")).download(asset, dir, { false }) {} }
        val nonZip = ByteArray(apk.size)
        invalid { client(nonZip).download(asset.copy(sha256 = hash(nonZip)), dir, { false }) {} }
        assertEquals(listOf(file), dir.listFiles()!!.toList())
    }

    @Test fun progressHasBoundedFrequencyAndNeverReportsAnUnverifiedCompletion() {
        val events = mutableListOf<Long>()
        val progress = AlphaReleaseClient.Progress(10_000L) { events += it }
        progress.read(80, 0L)
        progress.read(100, 0L)
        progress.read(500, 149_999_999L)
        progress.read(800, 150_000_000L)
        progress.read(899, 400_000_000L)
        progress.read(9_999, 410_000_000L)
        progress.read(10_000, 800_000_000L)
        assertEquals(listOf(100L, 800L, 9_999L), events)

        val asset = index().parse().assets.getValue("x86")
        val dir = temp.newFolder()
        events.clear()
        val changed = apk.copyOf().also { it[4]++ }
        try {
            client(changed).download(asset, dir, { false }) { events += it }
            fail("a different payload under the same tag must not be handed to Android")
        } catch (_: AlphaReleaseClient.AssetChanged) { }
        assertFalse(events.contains(asset.size))
        var checks = 0
        invalid { client(apk).download(asset, dir, { ++checks > 2 }) { events += it } }
        assertFalse(events.contains(asset.size))
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun explicitRetryWindowOutlivesBackoffAndIsBoundToBuild() {
        val cache = UpdateCache(local.key, 1000L, available = true, failed = true, retryUntil = 3600000L)
        assertTrue(cache.limited(local.key, 3599999L))
        assertTrue(cache.fresh(local.key, 3599999L))
        assertFalse(cache.fresh(local.key, 3600000L))
        assertFalse(cache.limited(installed, 2000L))
        assertFalse(cache.limited(local.key, 999L))
        assertEquals(0L, cache.badgeUntil(local.key, 3599999L))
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

    private fun bilingual(): JSONObject {
        val doc = history(Triple(100L, installed, "Current"), Triple(101L, published, "Update (#42)"))
        val note = JSONObject().put("sequence", 101).put("zh", "修复更新提示").put("en", "Fix update notices")
        // Fixed cross-language fixture shared with test_publish_alpha.py.
        return doc.put("localized", JSONArray().put(note))
            .put("localizedSha256", "351128723f1d50446f709c84f254b8bdd2a056115609ec95fd349bd46022a6b9")
    }

    @Test fun localizedChangesKeepTheSameVerifiedAnchorAndUseOneFetch() {
        val manifest = client(bilingual().toString().toByteArray()).manifest()
        assertEquals(1, requests.size)
        assertTrue(manifest.newerThan(local))
        val changes = AlphaHistory.since(manifest.history, local)
        assertFalse(changes.partial)
        assertEquals(AlphaHistory.Entry(101L, published, "Update (#42)", "修复更新提示", "Fix update notices"),
            changes.entries.single())
        assertTrue(AlphaHistory.since(manifest.history, local.copy(commit = "c".repeat(40))).entries.isEmpty())
        assertEquals(index().parse(), manifest.copy(history = emptyList()))
    }

    @Test fun evenARehashedExtensionCannotUseAnUnknownOrDuplicateAnchorOrHiddenText() {
        val original = AlphaHistory.parse(bilingual().apply { remove("localized") }.toString())
        fun rejects(vararg values: Pair<Long, String>) {
            val doc = bilingual()
            val notes = JSONArray()
            val data = buildString {
                append(doc.getString("historySha256")).append('\n')
                values.forEach { (seq, title) ->
                    notes.put(JSONObject().put("sequence", seq).put("zh", title).put("en", "Note"))
                    append("$seq\t$title\tNote\n")
                }
            }
            doc.put("localized", notes).put("localizedSha256", hash(data.toByteArray()))
            assertEquals(original, AlphaHistory.parse(doc.toString()))
        }
        rejects(99L to "未知")
        rejects(101L to "重复", 101L to "重复")
        rejects(101L to "后", 100L to "前")
        rejects(101L to "隐藏\u202e文字")
        rejects(101L to "超".repeat(81))
    }

    @Test fun invalidTranslationsKeepVerifiedOriginalsAndNeverChangeTheApk() {
        val original = AlphaHistory.parse(bilingual().apply { remove("localized") }.toString())
        fun edited(field: String, value: Any) = bilingual().apply {
            getJSONArray("localized").getJSONObject(0).put(field, value)
        }
        for (doc in listOf(
            bilingual().apply { remove("localizedSha256") },
            bilingual().put("localizedSha256", "0".repeat(64)),
            bilingual().put("localized", "invalid"),
            bilingual().apply { getJSONArray("localized").let { it.put(it.getJSONObject(0)) } },
            edited("zh", " 已替换"), edited("zh", "字".repeat(81)), edited("zh", "错\u202e误"),
            edited("en", "https://example.invalid"), edited("en", "  "), edited("en", 6),
            edited("sequence", 99), edited("sequence", "101"), edited("sequence", 101.5),
        )) assertEquals(original, AlphaHistory.parse(doc.toString()))
        assertTrue(AlphaHistory.parse(bilingual().apply {
            getJSONArray("history").getJSONObject(1).put("title", "Forged")
        }.toString()).history.isEmpty())
    }

    private fun history(vararg entries: Triple<Long, String, String>): JSONObject {
        val rows = JSONArray(entries.map { (seq, sha, title) ->
            JSONObject().put("sequence", seq).put("commit", sha).put("title", title)
        })
        val digest = hash(entries.joinToString("") { (n, sha, title) -> "$n $sha $title\n" }.toByteArray())
        return JSONObject().put("schema", 2).put("manifest", index())
            .put("history", rows).put("historySha256", digest)
    }

    @Test fun indexedChangesUseTheSameDownloadAndOnlyReportNewReleases() {
        val old = "c".repeat(40)
        val doc = history(Triple(98L, old, "Earlier"), Triple(99L, installed, "规则 · Fresh"),
            Triple(100L, installed, ""), Triple(101L, published, "Now"))
        val checked = client(doc.toString().toByteArray()).manifest()
        assertEquals(1, requests.size)
        assertEquals(index().parse(), checked.copy(history = emptyList()))
        assertEquals(listOf("Now"), AlphaHistory.since(checked.history, local).entries.map { it.title })
        val earlier = AlphaHistory.since(checked.history, local.copy(commit = old, sequence = 98L))
        assertFalse(earlier.partial)
        assertEquals(listOf(99L, 101L), earlier.entries.map { it.sequence })
        assertTrue(AlphaHistory.since(checked.history, local.copy(sequence = 7L)).partial)
        assertTrue(AlphaHistory.since(checked.history, local.copy(commit = old)).entries.isEmpty())
        val gaps = history(Triple(98L, old, "Old"), Triple(101L, published, "Now"))
        val changes = AlphaHistory.since(AlphaHistory.parse(gaps.toString()).history,
            local.copy(commit = old, sequence = 98L))
        assertTrue(changes.partial)
        assertEquals(listOf("Now"), changes.entries.map { it.title })
    }

    @Test fun invalidNotesCannotAuthorizeOrRedirectAnUpdateOrShowInventedEntries() {
        val current = Triple(101L, published, "Last")
        val earlier = Triple(100L, installed, "Before")
        val other = "c".repeat(40)
        for (doc in listOf(
            history(current, current), history(current, earlier), history(earlier),
            history(current.copy(second = installed)), history(current.copy(third = "a\nb")),
            history(current.copy(third = "a\u202eb")), history(current.copy(third = "界".repeat(81))),
            history(current).put("historySha256", "0".repeat(64)),
            history(current).apply { getJSONArray("history").getJSONObject(0).put("title", "Tampered") },
            history(current).apply { remove("history") },
            history(*Array(33) { Triple(69L + it, if (it == 32) published else other, "Row") }),
        )) {
            assertEquals(index().parse(), AlphaHistory.parse(doc.toString()))
        }
        invalid { AlphaHistory.parse(history(current).put("schema", 3).toString()) }
        invalid { AlphaHistory.parse(history(current).put("manifest", index().put("channel", "other")).toString()) }
        invalid { AlphaHistory.parse(history(current).toString() + "{}") }
        invalid { AlphaHistory.parse("[".repeat(6000)) }
    }
}

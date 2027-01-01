package com.github.kr328.clash.util

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile
import org.json.JSONObject
import org.json.JSONTokener

/** Only builds of the same Alpha publishing workflow have comparable sequence numbers. */
internal object AlphaUpdates {
    const val APPLICATION = "com.github.metacubex.clash.alpha"
    private const val WEB = "https://github.com/Moozy23232/ClashMetaForAndroid/releases"
    const val RELEASE = "$WEB/tag/Prerelease-alpha"
    const val DOWNLOAD = "$WEB/download/Prerelease-alpha/"
    const val INDEX = "alpha-update-v2.json"
    const val MAX_JSON = 16 * 1024
    private const val MAX_SEQUENCE = 9007199254740991L
    private val abis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "universal")
    private val commitPattern = Regex("[a-f0-9]{40}")
    private val digestPattern = Regex("[a-f0-9]{64}")
    private val versionPattern = Regex("""[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}\.Alpha""")
    private val timePattern = Regex("""20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z""")

    fun validCommit(value: String) = commitPattern.matches(value) && value.any { it != '0' }

    data class Installed(val commit: String, val sequence: Long, val code: Int) {
        val supported get() = validCommit(commit) && sequence in 1..MAX_SEQUENCE && code > 0
        val key get() = "alpha-v1:$commit:$sequence:$code"
    }

    data class Asset(val name: String, val size: Long, val sha256: String)

    data class Manifest(
        val commit: String, val sequence: Long, val code: Int, val builtAt: Long,
        val assets: Map<String, Asset>,
        val history: List<AlphaHistory.Entry> = emptyList(),
    ) {
        fun newerThan(local: Installed): Boolean {
            require(local.supported)
            if (local.commit == commit || sequence < local.sequence) return false
            // A re-run retains both run_number and SHA. A conflict is inconclusive.
            require(sequence != local.sequence && code >= local.code)
            return true
        }
    }

    /** Use the actual APK's split even on a device supporting multiple architectures. */
    fun installedAbi(sourceDir: String, supported: List<String>): String {
        val packaged = ZipFile(sourceDir).use { archive ->
            archive.entries().asSequence().map { it.name }
                .filter { it.startsWith("lib/") && it.endsWith(".so") }
                .map { it.substringAfter('/').substringBefore('/') }.toSet()
        }
        if (packaged == abis - "universal") return "universal"
        return requireNotNull(packaged.singleOrNull()?.takeIf { it in abis && it in supported })
    }

    private fun JSONObject.text(name: String) = get(name) as String

    private fun JSONObject.number(name: String, max: Long): Long {
        val value = get(name)
        require(value is Int || value is Long)
        return (value as Number).toLong().also { require(it in 1..max) }
    }

    fun parse(text: String): Manifest {
        // The fixed v1 schema has no free-form text, escaping or nested data beyond assets.
        // Bound nesting before invoking Android's recursive JSON parser.
        require(text.length in 1..MAX_JSON && text.count { it == '{' } == 6 &&
            text.count { it == '[' } == 1 && text.none { it == '\\' || it == '\u0000' })
        val reader = JSONTokener(text)
        val root = reader.nextValue() as JSONObject
        require(reader.nextClean() == '\u0000' && root.length() == 9)
        require(root.number("schema", 1) == 1L && root.text("channel") == "alpha")
        require(root.text("applicationId") == APPLICATION)
        val commit = root.text("commit")
        require(validCommit(commit))
        val sequence = root.number("sequence", MAX_SEQUENCE)
        val code = root.number("versionCode", 2100000000L).toInt()
        val version = root.text("versionName")
        require(versionPattern.matches(version))
        val stamp = root.text("builtAt")
        require(timePattern.matches(stamp))
        val builtAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(stamp)!!.time

        val files = root.getJSONArray("assets")
        require(files.length() == abis.size)
        val assets = mutableMapOf<String, Asset>()
        for (i in 0 until files.length()) {
            val file = files.getJSONObject(i)
            val abi = file.text("abi")
            require(file.length() == 4 && abi in abis && abi !in assets)
            val name = file.text("name")
            require(name == "cmfa-${version.removeSuffix(".Alpha")}-alpha-$abi-release.apk")
            val hash = file.text("sha256")
            require(digestPattern.matches(hash) && hash.any { it != '0' })
            assets[abi] = Asset(name, file.number("bytes", 536870912L), hash)
        }
        return Manifest(commit, sequence, code, builtAt, assets)
    }
}

internal data class UpdateCache(
    val build: String,
    val checkedAt: Long,
    val available: Boolean,
    val failed: Boolean,
    val retryUntil: Long = 0,
) {
    private val ttl get() = if (failed) 15 * 60_000L else 6 * 60 * 60_000L

    fun limited(installed: String, now: Long) =
        build == installed && failed && checkedAt > 0 && now >= checkedAt && now < retryUntil

    fun fresh(installed: String, now: Long): Boolean =
        limited(installed, now) ||
            (build == installed && checkedAt > 0 && now >= checkedAt && now - checkedAt < ttl)

    fun badgeUntil(installed: String, now: Long): Long =
        if (!failed && available && fresh(installed, now)) checkedAt + ttl else 0L
}

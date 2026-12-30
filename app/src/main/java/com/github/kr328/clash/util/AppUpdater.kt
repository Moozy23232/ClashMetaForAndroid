package com.github.kr328.clash.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.content.FileProvider
import com.github.kr328.clash.BuildConfig
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import com.github.kr328.clash.design.R as DesignR

/**
 * In-app update channel for this fork.
 *
 * Every CI build publishes APKs to the fixed "Prerelease-alpha" release of
 * Moozy23232/ClashMetaForAndroid with the same versionName/versionCode and
 * the same fixed signature, so "is there an update" is decided by comparing
 * the release asset's updated_at against this build's compile timestamp
 * (BuildConfig.BUILD_TIME, injected by build.gradle.kts). Only assets of
 * that one release are ever accepted, and installation always requires an
 * explicit user confirmation plus the system installer UI.
 */
object AppUpdater {
    // Primary source: the github.com web fragment listing release assets.
    // Unlike api.github.com (60 unauthenticated requests/hour/IP, easily
    // exhausted behind a shared proxy exit IP) the web endpoint is not
    // rate limited. The REST API remains only as a fallback.
    private const val EXPANDED_ASSETS_URL =
        "https://github.com/Moozy23232/ClashMetaForAndroid" +
            "/releases/expanded_assets/Prerelease-alpha"
    private const val RELEASE_API =
        "https://api.github.com/repos/Moozy23232/ClashMetaForAndroid" +
            "/releases/tags/Prerelease-alpha"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    private const val ASSET_PATH_PREFIX =
        "/Moozy23232/ClashMetaForAndroid/releases/download/"
    private val DOWNLOAD_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    // The asset is uploaded minutes after compilation finishes, so an
    // asset only counts as newer when it is clearly younger than this
    // build; otherwise the just-installed build would flag itself.
    private const val NEWER_TOLERANCE_MS = 10 * 60 * 1000L
    private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    private const val PREFS = "app_updater"
    private const val KEY_LAST_AUTO_CHECK = "last_auto_check"
    private const val KEY_SKIPPED_ASSET = "skipped_asset_key"

    data class UpdateInfo(
        // Stable identity for "skip this version": the asset file name plus
        // its update timestamp (the web fragment exposes no numeric id).
        val skipKey: String,
        val name: String,
        val url: String,
        // Exact byte size when known (API or HEAD Content-Length), else 0.
        val size: Long,
        // Human-readable size from the web fragment, for display only.
        val sizeText: String,
        val updatedAt: Long,
        // sha256 hex digest from the web fragment, when present.
        val sha256: String?,
    )

    private sealed class CheckResult {
        object UpToDate : CheckResult()
        data class Available(val info: UpdateInfo) : CheckResult()
        enum class FailKind { NETWORK, PARSE, RATE_LIMITED }
        data class Failed(val kind: FailKind) : CheckResult()
    }

    /** "Current build 2026-12-30 13:05 · abc1234" for the tools tab row. */
    fun buildInfoText(context: Context): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(BuildConfig.BUILD_TIME))
        return context.getString(
            DesignR.string.update_current_build,
            "$date · ${BuildConfig.BUILD_SHA.take(7)}"
        )
    }

    /** Manual check from the tools tab: always reports the outcome. */
    suspend fun manualCheck(activity: Activity) {
        when (val result = check()) {
            is CheckResult.Available ->
                showUpdateDialog(activity, result.info, allowSkip = false)
            CheckResult.UpToDate -> toast(
                activity, activity.getString(DesignR.string.update_up_to_date)
            )
            is CheckResult.Failed -> toast(
                activity,
                activity.getString(
                    when (result.kind) {
                        CheckResult.FailKind.RATE_LIMITED ->
                            DesignR.string.update_rate_limited
                        CheckResult.FailKind.PARSE ->
                            DesignR.string.update_parse_failed
                        CheckResult.FailKind.NETWORK ->
                            DesignR.string.update_check_failed
                    }
                )
            )
        }
    }

    /**
     * Automatic check on app start, throttled to once per 6 hours.
     * Silent unless an update the user has not skipped is available.
     */
    suspend fun autoCheck(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_AUTO_CHECK, 0L) < AUTO_CHECK_INTERVAL_MS)
            return
        prefs.edit().putLong(KEY_LAST_AUTO_CHECK, now).apply()

        val result = check()
        if (result is CheckResult.Available &&
            result.info.skipKey != prefs.getString(KEY_SKIPPED_ASSET, null)
        ) {
            showUpdateDialog(activity, result.info, allowSkip = true)
        }
    }

    private suspend fun check(): CheckResult = withContext(Dispatchers.IO) {
        // 1) Web fragment (not rate limited).
        var webParseFailed = false
        try {
            val html = httpGetWeb(EXPANDED_ASSETS_URL)
            if (html != null) {
                val info = parseExpandedAssets(html)
                if (info != null) {
                    // Null means the asset time could not be determined
                    // at all; treat as a parse failure and fall back.
                    decide(info)?.let { return@withContext it }
                }
                webParseFailed = true
            }
        } catch (e: Exception) {
            // fall through to the API fallback
        }
        // 2) REST API fallback (rate limited per IP).
        try {
            val body = httpGetApi(RELEASE_API)
                ?: return@withContext CheckResult.Failed(
                    if (webParseFailed) CheckResult.FailKind.PARSE
                    else CheckResult.FailKind.NETWORK
                )
            val info = parseRelease(body)
                ?: return@withContext CheckResult.Failed(
                    CheckResult.FailKind.PARSE
                )
            decide(info) ?: CheckResult.Failed(CheckResult.FailKind.PARSE)
        } catch (e: RateLimitedException) {
            CheckResult.Failed(CheckResult.FailKind.RATE_LIMITED)
        } catch (e: Exception) {
            CheckResult.Failed(CheckResult.FailKind.NETWORK)
        }
    }

    /** Null when the asset timestamp stays unknown after HEAD. */
    private fun decide(info: UpdateInfo): CheckResult? {
        // The web fragment gives no exact byte size; resolve it (and, if
        // the timestamp was missing, Last-Modified) via HEAD. Only when
        // the asset looks newer is the extra request worth it.
        var resolved = info
        if (resolved.updatedAt <= 0L ||
            resolved.updatedAt > BuildConfig.BUILD_TIME + NEWER_TOLERANCE_MS
        ) {
            resolved = resolveViaHead(resolved)
        }
        if (resolved.updatedAt <= 0L) return null
        return if (resolved.updatedAt >
            BuildConfig.BUILD_TIME + NEWER_TOLERANCE_MS
        ) CheckResult.Available(resolved) else CheckResult.UpToDate
    }

    private class RateLimitedException : Exception()

    /** GET the web fragment with browser-like headers; null on non-200. */
    private fun httpGetWeb(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", BROWSER_UA)
            connection.setRequestProperty(
                "Accept", "text/html,application/xhtml+xml"
            )
            return if (connection.responseCode == HttpURLConnection.HTTP_OK)
                connection.inputStream.bufferedReader().use { it.readText() }
            else null
        } finally {
            connection.disconnect()
        }
    }

    /** GET with GitHub API headers; null on a non-200 (except rate limit). */
    private fun httpGetApi(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "CMFA-Fork-Updater")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK ->
                    return connection.inputStream.bufferedReader().use { it.readText() }
                403, 429 -> throw RateLimitedException()
                else -> return null
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Parse the expanded_assets HTML fragment. Each asset block contains,
     * in order: the download href, a sha256 digest, a human size such as
     * "47.9 MB" and <relative-time datetime="2026-12-30T05:17:28Z">.
     * Fields are searched only within the block up to the next asset href
     * so values never bleed across assets. Missing fields degrade to
     * 0/empty and are resolved later via HEAD where possible.
     */
    private fun parseExpandedAssets(html: String): UpdateInfo? {
        val hrefRegex = Regex(
            """href="(/Moozy23232/ClashMetaForAndroid/releases/download/[^"]+\.apk)""""
        )
        val matches = hrefRegex.findAll(html).toList()
        if (matches.isEmpty()) return null
        val candidates = mutableListOf<UpdateInfo>()
        for ((index, match) in matches.withIndex()) {
            val path = match.groupValues[1]
            val name = path.substringAfterLast('/')
            val blockEnd = matches.getOrNull(index + 1)?.range?.first
                ?: minOf(html.length, match.range.last + 8192)
            val block = html.substring(match.range.last, blockEnd)
            val updatedAt = Regex(
                """<relative-time[^>]*datetime="([^"]+)""""
            ).find(block)?.groupValues?.get(1)
                ?.let { parseIso8601(it) } ?: 0L
            val sizeText = Regex(
                """([0-9]+(?:\.[0-9]+)?\s*(?:Bytes|KB|MB|GB))"""
            ).find(block)?.groupValues?.get(1)?.trim() ?: ""
            val sha256 = Regex("""sha256:([0-9a-f]{64})""")
                .find(block)?.groupValues?.get(1)
            candidates += UpdateInfo(
                skipKey = "$name@$updatedAt",
                name = name,
                url = "https://github.com$path",
                size = 0L,
                sizeText = sizeText,
                updatedAt = updatedAt,
                sha256 = sha256,
            )
        }
        return pickByAbi(candidates)
    }

    /**
     * HEAD the download URL (following redirects across GitHub download
     * hosts) to learn the exact size and, if needed, Last-Modified.
     * Returns the input unchanged on any failure.
     */
    private fun resolveViaHead(info: UpdateInfo): UpdateInfo {
        var url = info.url
        repeat(5) {
            val connection = try {
                URL(url).openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return info
            }
            try {
                connection.requestMethod = "HEAD"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", BROWSER_UA)
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val length = connection.contentLengthLong
                        val modified = connection.lastModified
                        return info.copy(
                            size = if (length > 0) length else info.size,
                            updatedAt = if (info.updatedAt > 0) info.updatedAt
                            else modified,
                            skipKey = if (info.updatedAt > 0) info.skipKey
                            else "${info.name}@$modified",
                        )
                    }
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: return info
                        val next = URL(URL(url), location)
                        if (next.protocol != "https" ||
                            next.host !in DOWNLOAD_HOSTS
                        ) return info
                        url = next.toString()
                    }
                    else -> return info
                }
            } catch (e: Exception) {
                return info
            } finally {
                connection.disconnect()
            }
        }
        return info
    }

    private fun pickByAbi(candidates: List<UpdateInfo>): UpdateInfo? {
        if (candidates.isEmpty()) return null
        for (abi in Build.SUPPORTED_ABIS) {
            candidates.firstOrNull { it.name.contains("-$abi-") }
                ?.let { return it }
        }
        return candidates.firstOrNull { it.name.contains("-universal-") }
            ?: candidates.first()
    }

    /**
     * Fallback: pick the APK asset from the REST API JSON. Only assets
     * hosted under this fork's own release download path are accepted.
     */
    private fun parseRelease(json: String): UpdateInfo? {
        val assets = JSONObject(json).optJSONArray("assets") ?: return null
        val candidates = mutableListOf<UpdateInfo>()
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk")) continue
            val url = asset.optString("browser_download_url")
            val parsed = try {
                URL(url)
            } catch (e: Exception) {
                continue
            }
            if (parsed.protocol != "https" || parsed.host != "github.com" ||
                !parsed.path.startsWith(ASSET_PATH_PREFIX)
            ) continue
            val updatedAt = parseIso8601(asset.optString("updated_at"))
            val size = asset.optLong("size")
            candidates += UpdateInfo(
                skipKey = "$name@$updatedAt",
                name = name,
                url = url,
                size = size,
                sizeText = if (size > 0)
                    String.format(Locale.US, "%.1f MB", size / 1048576.0)
                else "",
                updatedAt = updatedAt,
                sha256 = asset.optString("digest")
                    .removePrefix("sha256:")
                    .takeIf { it.length == 64 },
            )
        }
        return pickByAbi(candidates)
    }

    private fun parseIso8601(value: String): Long {
        // GitHub timestamps look like 2026-12-30T04:59:00Z
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return try {
            format.parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun showUpdateDialog(
        activity: Activity,
        info: UpdateInfo,
        allowSkip: Boolean,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val published = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(info.updatedAt))
        val sizeMb = when {
            info.size > 0 -> String.format(
                Locale.getDefault(), "%.1f MB", info.size / 1048576.0
            )
            info.sizeText.isNotEmpty() -> info.sizeText
            else -> "?"
        }

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(DesignR.string.update_available_title)
            .setMessage(
                activity.getString(
                    DesignR.string.update_available_message, published, sizeMb
                )
            )
            .setPositiveButton(DesignR.string.update_download_install) { _, _ ->
                downloadAndInstall(activity, info)
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (allowSkip) {
            builder.setNeutralButton(DesignR.string.update_skip_version) { _, _ ->
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SKIPPED_ASSET, info.skipKey).apply()
            }
        }
        builder.show()
    }

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        // Android 8+: installing needs the per-app unknown-sources grant.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(DesignR.string.update_install_permission_title)
                .setMessage(DesignR.string.update_install_permission_message)
                .setPositiveButton(DesignR.string.update_open_settings) { _, _ ->
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        val progress = ProgressBar(
            activity, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            isIndeterminate = info.size <= 0
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(progress)
        }
        var cancelled = false
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(DesignR.string.update_downloading)
            .setView(container)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled = true }
            .setCancelable(false)
            .show()

        Thread {
            val file = try {
                downloadApk(activity, info, { cancelled }) { percent ->
                    activity.runOnUiThread {
                        if (!cancelled) progress.progress = percent
                    }
                }
            } catch (e: Exception) {
                null
            }
            activity.runOnUiThread {
                dialog.dismiss()
                when {
                    cancelled -> Unit
                    file == null -> toast(
                        activity,
                        activity.getString(DesignR.string.update_download_failed)
                    )
                    else -> install(activity, file)
                }
            }
        }.start()
    }

    /**
     * Download following redirects manually so every hop stays on a
     * GitHub download host. Returns the file, or null on failure or
     * cancellation; partial files are deleted in both cases.
     */
    private fun downloadApk(
        activity: Activity,
        info: UpdateInfo,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit,
    ): File? {
        val dir = File(
            activity.getExternalFilesDir(null) ?: activity.cacheDir, "updates"
        ).apply { mkdirs() }
        val target = File(dir, "update.apk")
        val partial = File(dir, "update.apk.part")
        partial.delete()

        var url = info.url
        repeat(5) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("User-Agent", BROWSER_UA)
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        connection.inputStream.use { input ->
                            partial.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    if (isCancelled()) {
                                        partial.delete()
                                        return null
                                    }
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    done += read
                                    if (info.size > 0)
                                        onProgress((done * 100 / info.size).toInt())
                                }
                            }
                        }
                        if (!verifyApk(partial, info)) {
                            partial.delete()
                            return null
                        }
                        target.delete()
                        return if (partial.renameTo(target)) target else null
                    }
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: return null
                        val next = URL(URL(url), location)
                        if (next.protocol != "https" ||
                            next.host !in DOWNLOAD_HOSTS
                        ) return null
                        url = next.toString()
                    }
                    else -> return null
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    /**
     * Integrity check before handing the file to the installer: exact
     * size when known, sha256 when the release page provided one, and
     * always non-empty with a ZIP ("PK") header since an APK is a zip.
     */
    private fun verifyApk(file: File, info: UpdateInfo): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        if (info.size > 0 && file.length() != info.size) return false
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val header = ByteArray(2)
                if (input.read(header) != 2 ||
                    header[0] != 'P'.code.toByte() ||
                    header[1] != 'K'.code.toByte()
                ) return false
                digest.update(header)
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val expected = info.sha256 ?: return true
            digest.digest().joinToString("") { "%02x".format(it) } == expected
        } catch (e: Exception) {
            false
        }
    }

    private fun install(activity: Activity, file: File) {
        val uri = FileProvider.getUriForFile(
            activity, "${activity.packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            toast(
                activity,
                activity.getString(DesignR.string.update_download_failed)
            )
        }
    }

    private fun toast(activity: Activity, text: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }
}

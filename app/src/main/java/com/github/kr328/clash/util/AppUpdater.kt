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
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/** Only descendant Alpha builds can be offered. Installation always requires user action. */
object AppUpdater {
    private const val EXPANDED_ASSETS_URL = "${AlphaUpdates.WEB}/releases/expanded_assets/${AlphaUpdates.TAG}"
    private const val RELEASE_API = "${AlphaUpdates.API}/releases/tags/${AlphaUpdates.TAG}"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    private const val ASSET_PATH_PREFIX =
        "/${AlphaUpdates.REPO}/releases/download/${AlphaUpdates.TAG}/"
    private val DOWNLOAD_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private const val PREFS = "app_updater"
    private const val KEY_CHECKED = "checked_at"
    private const val KEY_BUILD = "checked_build"
    private const val KEY_AVAILABLE = "available"
    private const val KEY_FAILED = "failed"
    private const val KEY_SKIPPED_ASSET = "skipped_asset_key"
    private val checkLock = Mutex()
    private val badgeUntil = MutableStateFlow(0L)

    data class UpdateInfo(
        // Preserve previous skip preferences keyed by name + upload time.
        val skipKey: String,
        val name: String,
        val url: String,
        // Exact byte size from the API, or zero for a web result.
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
        if (BuildConfig.FLAVOR != "alpha") {
            toast(activity, activity.getString(DesignR.string.update_alpha_only))
            return
        }
        when (val result = refresh(activity, manual = true) ?: return) {
            is CheckResult.Available ->
                showUpdateDialog(activity, result.info)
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

    /** Activity-owned collectors update both tools surfaces, even after a manual check. */
    suspend fun observeBadge(show: (Boolean) -> Unit) {
        badgeUntil.collectLatest { until ->
            val remaining = until - System.currentTimeMillis()
            show(remaining > 0)
            if (remaining > 0) {
                delay(remaining)
                show(false)
            }
        }
    }

    /** Triggered only by a foreground entry. A manual check always bypasses the cache. */
    suspend fun autoCheck(context: Context) {
        if (BuildConfig.FLAVOR == "alpha") refresh(context, manual = false)
    }

    private suspend fun refresh(context: Context, manual: Boolean): CheckResult? = checkLock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val installed = BuildConfig.BUILD_SHA
        val now = System.currentTimeMillis()
        val cached = UpdateCache(
            prefs.getString(KEY_BUILD, null).orEmpty(), prefs.getLong(KEY_CHECKED, 0L),
            prefs.getBoolean(KEY_AVAILABLE, false), prefs.getBoolean(KEY_FAILED, false)
        )
        if (!manual && cached.fresh(installed, now)) {
            badgeUntil.value = cached.badgeUntil(installed, now)
            return@withLock null
        }
        if (!cached.fresh(installed, now)) badgeUntil.value = 0L
        val result = withContext(Dispatchers.IO) { check(installed) }
        val checked = System.currentTimeMillis()
        val available = result is CheckResult.Available &&
            prefs.getString(KEY_SKIPPED_ASSET, null) != result.info.skipKey
        val updated = UpdateCache(installed, checked, available, result is CheckResult.Failed)
        prefs.edit().putString(KEY_BUILD, installed).putLong(KEY_CHECKED, checked)
            .putBoolean(KEY_AVAILABLE, available).putBoolean(KEY_FAILED, updated.failed).apply()
        badgeUntil.value = updated.badgeUntil(installed, checked)
        result
    }

    private fun check(installed: String): CheckResult {
        val invalid = CheckResult.Failed(CheckResult.FailKind.PARSE)
        val network = CheckResult.Failed(CheckResult.FailKind.NETWORK)
        if (!AlphaUpdates.validCommit(installed)) return invalid
        return try {
            val published = publishedCommit() ?: return invalid
            val relation = AlphaUpdates.compare(installed, published) {
                // Page 2 omits the potentially huge first page of file patches.
                val url = "${AlphaUpdates.API}/compare/$installed...$published?per_page=1&page=2"
                httpGetApi(url)?.let(::JSONObject) ?: throw java.io.IOException()
            }
            when (relation) {
                AlphaUpdates.Relation.CURRENT -> CheckResult.UpToDate
                AlphaUpdates.Relation.UNKNOWN -> invalid
                AlphaUpdates.Relation.NEWER -> {
                    val webInfo = try {
                        httpGetWeb(EXPANDED_ASSETS_URL)?.let(::parseExpandedAssets)
                    } catch (_: java.io.IOException) {
                        null
                    }
                    val info = webInfo?.takeIf { it.updatedAt > 0 && it.sha256 != null }
                        ?: parseRelease(httpGetApi(RELEASE_API) ?: return network)
                        ?: return invalid
                    // The fixed tag is deleted and recreated on every release. Don't
                    // advertise an asset if publication changed during this check.
                    if (info.updatedAt <= 0L || info.sha256 == null || publishedCommit() != published) {
                        return invalid
                    }
                    CheckResult.Available(info)
                }
            }
        } catch (_: RateLimitedException) {
            CheckResult.Failed(CheckResult.FailKind.RATE_LIMITED)
        } catch (_: org.json.JSONException) {
            invalid
        } catch (_: Exception) {
            network
        }
    }

    private fun publishedCommit(): String? {
        // A release's target_commitish can just be "main". Resolve the actual tag.
        val page = try {
            httpGetWeb("${AlphaUpdates.WEB}/releases/tag/${AlphaUpdates.TAG}")
        } catch (_: java.io.IOException) {
            null
        }
        page?.let(AlphaUpdates::parseReleasePage)?.let { return it }
        val ref = httpGetApi("${AlphaUpdates.API}/git/ref/tags/${AlphaUpdates.TAG}")
            ?: throw java.io.IOException()
        return AlphaUpdates.parseRef(JSONObject(ref))
    }

    private class RateLimitedException : Exception()

    /** GET the web fragment with browser-like headers; null on non-200. */
    private fun httpGetWeb(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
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
            connection.instanceFollowRedirects = false
            connection.useCaches = false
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
     * 0/empty. An incomplete release cannot trigger an update.
     */
    private fun parseExpandedAssets(html: String): UpdateInfo? {
        val hrefRegex = Regex(
            """href="($ASSET_PATH_PREFIX[^"/]+\.apk)""""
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

    private fun pickByAbi(candidates: List<UpdateInfo>): UpdateInfo? {
        val name = AlphaUpdates.pickApk(candidates.map { it.name }, Build.SUPPORTED_ABIS.toList())
            ?: return null
        return candidates.singleOrNull { it.name == name }
    }

    /**
     * Fallback: pick the APK asset from the REST API JSON. Only assets
     * hosted under this fork's own release download path are accepted.
     */
    private fun parseRelease(json: String): UpdateInfo? {
        val release = JSONObject(json)
        if (release.optString("tag_name") != AlphaUpdates.TAG || !release.optBoolean("prerelease") ||
            release.optBoolean("draft")
        ) return null
        val assets = release.optJSONArray("assets") ?: return null
        val candidates = mutableListOf<UpdateInfo>()
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk") || asset.optString("state") != "uploaded") continue
            val url = asset.optString("browser_download_url")
            if (url != "https://github.com$ASSET_PATH_PREFIX$name") continue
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

        MaterialAlertDialogBuilder(activity)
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
            .setNeutralButton(DesignR.string.update_skip_version) { _, _ ->
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SKIPPED_ASSET, info.skipKey)
                    .putBoolean(KEY_AVAILABLE, false).apply()
                badgeUntil.value = 0L
            }
            .show()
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
                        if (!cancelled) {
                            progress.isIndeterminate = false
                            progress.progress = percent
                        }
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
                        val total = info.size.takeIf { it > 0 }
                            ?: connection.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L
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
                                    if (total > 0) onProgress((done * 100 / total).toInt())
                                }
                            }
                        }
                        if (!verifyApk(partial, info.copy(size = total))) {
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
     * size when known, the SHA-256 of the offered release asset, and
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
            val expected = info.sha256 ?: return false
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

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
    private const val RELEASE_API =
        "https://api.github.com/repos/Moozy23232/ClashMetaForAndroid" +
            "/releases/tags/Prerelease-alpha"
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
    private const val KEY_SKIPPED_ASSET_ID = "skipped_asset_id"

    data class UpdateInfo(
        val assetId: Long,
        val name: String,
        val url: String,
        val size: Long,
        val updatedAt: Long,
    )

    private sealed class CheckResult {
        object UpToDate : CheckResult()
        data class Available(val info: UpdateInfo) : CheckResult()
        data class Failed(val rateLimited: Boolean) : CheckResult()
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
                    if (result.rateLimited) DesignR.string.update_rate_limited
                    else DesignR.string.update_check_failed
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
            result.info.assetId != prefs.getLong(KEY_SKIPPED_ASSET_ID, -1L)
        ) {
            showUpdateDialog(activity, result.info, allowSkip = true)
        }
    }

    private suspend fun check(): CheckResult = withContext(Dispatchers.IO) {
        try {
            val body = httpGet(RELEASE_API)
                ?: return@withContext CheckResult.Failed(rateLimited = false)
            val info = parseRelease(body)
                ?: return@withContext CheckResult.Failed(rateLimited = false)
            if (info.updatedAt > BuildConfig.BUILD_TIME + NEWER_TOLERANCE_MS)
                CheckResult.Available(info)
            else
                CheckResult.UpToDate
        } catch (e: RateLimitedException) {
            CheckResult.Failed(rateLimited = true)
        } catch (e: Exception) {
            CheckResult.Failed(rateLimited = false)
        }
    }

    private class RateLimitedException : Exception()

    /** GET with GitHub API headers; null on a non-200 (except rate limit). */
    private fun httpGet(url: String): String? {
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
     * Pick the APK asset matching this device's ABI (in preference order),
     * falling back to the universal APK. Only assets hosted under this
     * fork's own release download path are accepted.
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
            candidates += UpdateInfo(
                assetId = asset.optLong("id"),
                name = name,
                url = url,
                size = asset.optLong("size"),
                updatedAt = parseIso8601(asset.optString("updated_at")),
            )
        }
        if (candidates.isEmpty()) return null

        for (abi in Build.SUPPORTED_ABIS) {
            candidates.firstOrNull { it.name.contains("-$abi-") }
                ?.let { return it }
        }
        return candidates.firstOrNull { it.name.contains("-universal-") }
            ?: candidates.first()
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
        val sizeMb = String.format(Locale.getDefault(), "%.1f MB", info.size / 1048576.0)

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
                    .edit().putLong(KEY_SKIPPED_ASSET_ID, info.assetId).apply()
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
                    file == null || file.length() != info.size -> toast(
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
                connection.setRequestProperty("User-Agent", "CMFA-Fork-Updater")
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
                        if (partial.length() != info.size) {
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

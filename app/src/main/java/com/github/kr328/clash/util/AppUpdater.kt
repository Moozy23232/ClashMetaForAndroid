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
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.view.UpdateSheet
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.github.kr328.clash.design.R as DesignR

/** Installation is limited to ordered Alpha releases and always needs user confirmation. */
object AppUpdater {
    private val client = AlphaReleaseClient()
    private val installed = AlphaUpdates.Installed(
        BuildConfig.BUILD_SHA, BuildConfig.ALPHA_RELEASE_SEQUENCE, BuildConfig.VERSION_CODE
    )
    private val eligible = BuildConfig.FLAVOR == "alpha" && !BuildConfig.DEBUG &&
        BuildConfig.APPLICATION_ID == AlphaUpdates.APPLICATION && installed.supported

    private const val KEY_RETRY = "retry_until"
    private const val PREFS = "app_updater"
    private const val KEY_CHECKED = "checked_at"
    private const val KEY_BUILD = "checked_build"
    private const val KEY_AVAILABLE = "available"
    private const val KEY_FAILED = "failed"
    private const val KEY_SKIPPED_ASSET = "skipped_asset_key"
    private val checkLock = Mutex()
    private val badgeUntil = MutableStateFlow(0L)

    private data class UpdateInfo(
        val skipKey: String,
        val asset: AlphaUpdates.Asset,
        val builtAt: Long,
        val sequence: Long,
        val changes: AlphaHistory.Changes,
    )

    private sealed class CheckResult {
        object UpToDate : CheckResult()
        data class Available(val info: UpdateInfo) : CheckResult()
        enum class FailKind { NETWORK, PARSE, RATE_LIMITED }
        data class Failed(val kind: FailKind, val retryAt: Long = 0L) : CheckResult()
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
        if (!eligible) {
            showReleaseLink(activity, DesignR.string.update_unordered)
            return
        }
        when (val result = refresh(activity, manual = true) ?: return) {
            is CheckResult.Available -> showUpdateDialog(activity, result.info)
            CheckResult.UpToDate -> toast(activity, activity.getString(DesignR.string.update_up_to_date))
            is CheckResult.Failed -> showReleaseLink(activity, when (result.kind) {
                CheckResult.FailKind.RATE_LIMITED -> DesignR.string.update_rate_limited
                CheckResult.FailKind.PARSE -> DesignR.string.update_parse_failed
                CheckResult.FailKind.NETWORK -> DesignR.string.update_check_failed
            })
        }
    }

    private fun showReleaseLink(activity: Activity, message: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(DesignR.string.check_update)
            .setMessage(message)
            .setPositiveButton(DesignR.string.update_open_release) { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AlphaUpdates.RELEASE)))
                } catch (_: android.content.ActivityNotFoundException) {
                    toast(activity, AlphaUpdates.RELEASE)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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

    /** Foreground only. Manual checks bypass the TTL but respect an explicit Retry-After. */
    suspend fun autoCheck(context: Context) {
        if (eligible) refresh(context, manual = false)
    }

    private suspend fun refresh(context: Context, manual: Boolean): CheckResult? = checkLock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cached = UpdateCache(
            prefs.getString(KEY_BUILD, null).orEmpty(), prefs.getLong(KEY_CHECKED, 0L),
            prefs.getBoolean(KEY_AVAILABLE, false), prefs.getBoolean(KEY_FAILED, false),
            prefs.getLong(KEY_RETRY, 0L)
        )
        badgeUntil.value = cached.badgeUntil(installed.key, now)
        if (cached.limited(installed.key, now)) {
            return@withLock CheckResult.Failed(CheckResult.FailKind.RATE_LIMITED, cached.retryUntil)
        }
        if (!manual && cached.fresh(installed.key, now)) return@withLock null
        val result = withContext(Dispatchers.IO) { check(context.applicationInfo.sourceDir) }
        remember(context, result)
        result
    }

    private fun remember(context: Context, result: CheckResult) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val checked = System.currentTimeMillis()
        val available = result is CheckResult.Available &&
            prefs.getString(KEY_SKIPPED_ASSET, null) != result.info.skipKey
        val updated = UpdateCache(installed.key, checked, available, result is CheckResult.Failed,
            (result as? CheckResult.Failed)?.retryAt ?: 0L)
        prefs.edit().putString(KEY_BUILD, installed.key).putLong(KEY_CHECKED, checked)
            .putBoolean(KEY_AVAILABLE, available).putBoolean(KEY_FAILED, updated.failed)
            .putLong(KEY_RETRY, updated.retryUntil).apply()
        badgeUntil.value = updated.badgeUntil(installed.key, checked)
    }

    private fun check(source: String): CheckResult = try {
        val manifest = client.manifest()
        if (manifest.newerThan(installed)) {
            val abi = AlphaUpdates.installedAbi(source, Build.SUPPORTED_ABIS.toList())
            CheckResult.Available(UpdateInfo(
                manifest.commit, manifest.assets.getValue(abi), manifest.builtAt,
                manifest.sequence, AlphaHistory.since(manifest.history, installed)
            ))
        } else CheckResult.UpToDate
    } catch (e: Exception) {
        failure(e)
    }

    private fun failure(e: Exception) = when (e) {
        is AlphaReleaseClient.RateLimited ->
            CheckResult.Failed(CheckResult.FailKind.RATE_LIMITED, e.retryAt)
        is AlphaReleaseClient.MissingAsset -> CheckResult.Failed(CheckResult.FailKind.PARSE)
        is IOException -> CheckResult.Failed(CheckResult.FailKind.NETWORK)
        else -> CheckResult.Failed(CheckResult.FailKind.PARSE)
    }

    private fun showUpdateDialog(
        activity: Activity,
        info: UpdateInfo,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val published = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(info.builtAt))
        val sizeMb = String.format(Locale.getDefault(), "%.1f MiB", info.asset.size / 1048576.0)

        val dialog = AppBottomSheetDialog(activity)
        dialog.setDashboardContent(UpdateSheet(
            activity, installed.sequence, info.sequence, published, sizeMb,
            info.changes.entries.map { UpdateSheet.Change(it.sequence, it.title) }, info.changes.partial,
            close = dialog::dismiss,
            download = {
                dialog.dismiss()
                downloadAndInstall(activity, info)
            },
            skip = {
                dialog.dismiss()
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SKIPPED_ASSET, info.skipKey)
                    .putBoolean(KEY_AVAILABLE, false).apply()
                badgeUntil.value = 0L
            },
        ))
        dialog.show()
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
            isIndeterminate = false
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(progress)
        }
        val cancelled = AtomicBoolean()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(DesignR.string.update_downloading)
            .setView(container)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled.set(true) }
            .setCancelable(false)
            .show()

        Thread {
            val result = runCatching {
                client.download(info.asset, File(activity.cacheDir, "updates"), cancelled::get) { percent ->
                    activity.runOnUiThread {
                        if (!cancelled.get()) progress.progress = percent
                    }
                }
            }
            activity.runOnUiThread {
                val file = result.getOrNull()
                if (!activity.isDestroyed) dialog.dismiss()
                if (cancelled.get() || activity.isFinishing || activity.isDestroyed) {
                    file?.delete()
                } else if (file != null) {
                    install(activity, file)
                } else {
                    val error = failure(result.exceptionOrNull() as? Exception ?: IOException())
                    remember(activity, error)
                    showReleaseLink(activity, if (error.kind == CheckResult.FailKind.RATE_LIMITED)
                        DesignR.string.update_rate_limited else DesignR.string.update_download_failed)
                }
            }
        }.start()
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

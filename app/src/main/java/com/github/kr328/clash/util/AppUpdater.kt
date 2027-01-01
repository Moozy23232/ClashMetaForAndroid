package com.github.kr328.clash.util

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.design.view.UpdateSheet
import com.github.kr328.clash.design.view.UpdateSheet.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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

    private const val TAG = "manual-update"

    internal fun versionLabel(): String = if (BuildConfig.FLAVOR == "alpha" && installed.sequence > 0)
        "Alpha ${installed.sequence}" else BuildConfig.VERSION_NAME

    internal fun buildInfoText(context: Context): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(BuildConfig.BUILD_TIME))
        return context.getString(
            DesignR.string.update_current_build,
            "$date · ${BuildConfig.BUILD_SHA.take(7)}"
        )
    }

    fun manualCheck(activity: FragmentActivity) {
        val manager = activity.supportFragmentManager
        if (activity.isFinishing || activity.isDestroyed || manager.isStateSaved ||
            manager.findFragmentByTag(TAG) != null) return
        UpdateDialog().showNow(manager, TAG)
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

    /** An explicit check belongs to one dialog. Retain data, never an Activity or its views. */
    internal class Session(application: Application) : AndroidViewModel(application) {
        private val app = application
        private val scope = MainScope()
        private val state = MutableStateFlow<Step>(Step.CheckAgain)
        val steps = state.asStateFlow()
        private var available: UpdateInfo? = null
        private var verified: File? = null
        private var shared = false

        fun check() {
            if (state.value !is Step.CheckAgain && state.value !is Step.Notice) return
            if (BuildConfig.FLAVOR != "alpha") {
                state.value = Step.Notice(DesignR.string.update_alpha_only, retry = false, releases = false)
                return
            }
            if (!eligible) {
                state.value = Step.Notice(DesignR.string.update_unordered, retry = false)
                return
            }
            state.value = Step.Checking
            scope.launch {
                state.value = when (val result = refresh(app, manual = true)) {
                    is CheckResult.Available -> {
                        available = result.info
                        Step.Available(result.info.release())
                    }
                    is CheckResult.Failed -> errorPage(result)
                    else -> Step.Current
                }
            }
        }

        private fun UpdateInfo.release() = UpdateSheet.Release(
            sequence, builtAt, asset.size,
            changes.entries.map { UpdateSheet.Change(it.sequence, it.title, it.zh, it.en) }, changes.partial,
        )

        private fun errorPage(failed: CheckResult.Failed) = Step.Notice(when (failed.kind) {
            CheckResult.FailKind.RATE_LIMITED -> DesignR.string.update_rate_limited
            CheckResult.FailKind.PARSE -> DesignR.string.update_parse_failed
            CheckResult.FailKind.NETWORK -> DesignR.string.update_check_failed
        }, retry = true)

        fun skip() {
            if (state.value !is Step.Available) return
            val key = available?.skipKey ?: return
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SKIPPED_ASSET, key)
                .putBoolean(KEY_AVAILABLE, false).apply()
            badgeUntil.value = 0L
        }

        fun allowed() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            app.packageManager.canRequestPackageInstalls()

        fun resumePermission() {
            if (state.value is Step.Permission && allowed()) proceed()
        }

        fun proceed() {
            val info = available ?: return
            val release = when (val step = state.value) {
                is Step.Available -> step.release
                is Step.Permission -> step.release
                else -> return
            }
            if (!allowed()) {
                state.value = Step.Permission(release)
                return
            }
            if (verified != null) {
                state.value = Step.Verified(release)
                return
            }
            state.value = Step.Downloading(release, 0)
            scope.launch {
                // A cancelled withContext can discard its result even after
                // verification. Keep ownership until the main thread receives it.
                var temp: File? = null
                try {
                    withContext(Dispatchers.IO) {
                        val job = coroutineContext.job
                        temp = client.download(info.asset, File(app.cacheDir, "updates"), { !job.isActive }) { bytes ->
                            if (job.isActive) state.value = Step.Downloading(release, bytes)
                        }
                    }
                    ensureActive()
                    verified = checkNotNull(temp)
                    temp = null
                    state.value = Step.Verified(release)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    val reason = failure(e)
                    remember(app, reason)
                    available = null
                    state.value = Step.Notice(when (e) {
                        is AlphaReleaseClient.RateLimited -> DesignR.string.update_rate_limited
                        is AlphaReleaseClient.MissingAsset, is AlphaReleaseClient.AssetChanged -> DesignR.string.update_changed
                        else -> DesignR.string.update_download_failed
                    }, retry = true)
                } finally {
                    temp?.delete()
                }
            }
        }

        fun handoff(start: (File) -> Unit) {
            val release = when (val step = state.value) {
                is Step.Verified -> step.release
                is Step.Handoff -> step.release
                else -> return
            }
            if (!allowed()) {
                state.value = Step.Permission(release)
                return
            }
            val file = verified
            if (file == null || !file.isFile) {
                verified = null
                available = null
                state.value = Step.Notice(DesignR.string.update_download_failed, retry = true)
                return
            }
            try {
                start(file)
                shared = true
                state.value = Step.Handoff(release, failed = false)
            } catch (_: Exception) {
                state.value = Step.Handoff(release, failed = true)
            }
        }

        fun settingsUnavailable() {
            val permission = state.value as? Step.Permission ?: return
            state.value = permission.copy(settingsFailed = true)
        }

        fun noBrowser() {
            when (val old = state.value) {
                is Step.Notice -> state.value = old.copy(message = DesignR.string.update_link_failed, releases = false)
                is Step.Handoff -> if (old.failed) state.value = old.copy(browserMissing = true)
                else -> Unit
            }
        }

        fun cancel() {
            scope.cancel()
            if (!shared) verified?.delete()
            verified = null
        }

        override fun onCleared() = cancel()
    }
}

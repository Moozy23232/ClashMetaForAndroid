package com.github.kr328.clash.design

import android.content.Context
import android.os.SystemClock
import android.view.View
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.decodeTraffic
import com.github.kr328.clash.design.databinding.DesignMainBinding
import android.widget.TextView
import com.github.kr328.clash.design.util.applyDashHeaderScrim
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.design.view.DashboardStatus
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.view.DashboardWidget
import com.github.kr328.clash.design.view.DashboardWidgets
import com.github.kr328.clash.design.view.DashboardTraffic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainDesign(context: Context) : Design<MainDesign.Request>(context) {
    // Enum (not sealed objects) so data-binding generated Java can
    // reference entries as Request.OpenAbout from layout expressions.
    enum class Request {
        ToggleStatus,
        PatchModeRule,
        PatchModeGlobal,
        PatchModeDirect,
        OpenProfiles,
        SwitchProfile,
        OpenProxy,
        RefreshProfile,
        CheckExitIp,
        ExitIpDetails,
        DashboardChanged,
        NetworkSettings,
        RefreshLocalWidgets
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    private val status = DashboardStatus(
        checkNotNull(root.findViewById<View>(R.id.status_card)),
        toggle = { request(Request.ToggleStatus) },
        refresh = { request(Request.CheckExitIp) },
        details = { request(Request.ExitIpDetails) },
    )

    private var lastTrafficTotal: Long? = null
    private val preferences = UiStore(context)
    var onExitVisibilityChanged: (() -> Unit)? = null
    private val widgets: DashboardWidgets = DashboardWidgets(root, status, preferences.dashboardLayout,
        onSave = {
            preferences.dashboardLayout = it
            onExitVisibilityChanged?.invoke()
            lastTrafficTotal = null
            if (!shows(DashboardWidget.Speed)) clearTrafficHistory()
            request(Request.DashboardChanged)
        },
        onNetwork = { request(Request.NetworkSettings) },
        onRefresh = { request(Request.RefreshLocalWidgets) },
    )

    fun cancelEditing() = widgets.cancel()
    fun setSheetOccluded(occluded: Boolean) { binding.dashboardList.occluded = occluded }
    fun shows(widget: DashboardWidget): Boolean = widgets.contains(widget)
    val exitVisible get() = widgets.exitVisible
    val durationVisible get() = widgets.durationVisible

    fun setWidget(widget: DashboardWidget, value: String?, hint: String?) =
        widgets.set(widget, value, hint)

    fun setProfileAlternatives(available: Boolean) {
        binding.canSwitchProfile = available
    }

    val pendingPowerTarget: Boolean? get() = status.pendingTarget

    fun finishPowerRequest(running: Boolean) = status.setRunning(running, finished = true)

    /**
     * FlClash-style profile card from the real active profile.
     * Rows without real data (no subscription info / no expiry) are
     * hidden instead of showing invented values.
     */
    suspend fun setActiveProfile(profile: Profile?) {
        withContext(Dispatchers.Main.immediate) {
            binding.profileName = profile?.name
            binding.canRefreshProfile =
                profile != null && profile.imported &&
                    profile.type != Profile.Type.File

            val updated = if (profile != null && profile.updatedAt > 0) {
                context.getString(
                    R.string.dash_format_updated,
                    (System.currentTimeMillis() - profile.updatedAt)
                        .coerceAtLeast(0)
                        .elapsedIntervalString(context)
                )
            } else {
                null
            }
            val expire = if (profile != null && profile.expire > 0) {
                val remaining = profile.expire - System.currentTimeMillis()
                if (remaining < 0) {
                    context.getString(R.string.dash_expired)
                } else {
                    val days = (remaining + 86_399_999L) / 86_400_000L
                    context.getString(
                        R.string.dash_format_expire_days,
                        days.toInt()
                    )
                }
            } else {
                null
            }
            binding.profileUpdated = updated
            binding.profileExpire = expire
            binding.hasProfileMeta = updated != null || expire != null

            val up = profile?.upload ?: 0L
            val down = profile?.download ?: 0L
            val total = profile?.total ?: 0L
            if (total > 1 && up >= 0 && down >= 0 && up <= Long.MAX_VALUE - down) {
                val used = up + down
                val progress = (used * 1000.0 / total).toInt().coerceIn(0, 1000)
                binding.hasProfileUsage = true
                binding.profileUsedPercent = context.getString(
                    R.string.dash_format_used_percent,
                    progress / 10
                )
                binding.profileUsage =
                    used.toBytesString() + " / " + total.toBytesString()
                binding.profileProgress = progress
            } else {
                binding.hasProfileUsage = false
                binding.profileUsedPercent = null
                binding.profileUsage = null
                binding.profileProgress = 0
            }
        }
    }

    private var lastGroupNames: List<String>? = null

    /** Strategy-group card: real group count + first-letter chips. */
    suspend fun setProxyGroups(names: List<String>) {
        withContext(Dispatchers.Main.immediate) {
            if (lastGroupNames == names) return@withContext
            lastGroupNames = names.toList()
            binding.proxyGroupCount = names.size.toString()

            val container = binding.groupChips
            container.removeAllViews()
            val density = context.resources.displayMetrics.density
            // Cap chips so a long group list cannot overflow the card;
            // the count above still shows the real total.
            val previews = names.take(4).map { name ->
                val title = name.trim()
                if (title.isEmpty()) "?" else title.substring(0, title.offsetByCodePoints(0, 1))
            } + if (names.size > 4) listOf("+${names.size - 4}") else emptyList()
            previews.forEachIndexed { index, name ->
                val chip = TextView(context).apply {
                    text = name
                    textSize = if (name.startsWith("+")) 11f else 13f
                    setTextColor(
                        context.resolveThemedColor(R.attr.dashTextPrimary)
                    )
                    gravity = android.view.Gravity.CENTER
                    includeFontPadding = false
                    setBackgroundResource(R.drawable.bg_dash_chip_unselected)
                }
                val size = (36 * density).toInt()
                val params = android.widget.LinearLayout.LayoutParams(
                    size, size
                ).apply {
                    // Slight overlap, like the FlClash stacked chips.
                    if (index > 0) marginStart = (-10 * density).toInt()
                }
                container.addView(chip, params)
            }
        }
    }

    private var lastRunning: Boolean? = null

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main.immediate) {
            lastRunning = running
            status.setRunning(running)
            setWidget(DashboardWidget.Service, context.getString(if (running) R.string.running else R.string.stopped),
                context.getString(R.string.widget_session))
            if (!running) clearTrafficHistory()
        }
    }

    private var lastTrafficNow: Long? = null
    private var lastSampleAt = -1L
    private var lastSpeed = 0L.decodeTraffic()

    // Event refreshes can arrive just before a tick which is due to append a chart point.
    fun speedSampleDue(at: Long = SystemClock.elapsedRealtime()): Boolean =
        lastSampleAt < 0 || at - lastSampleAt >= 900L

    suspend fun setTraffic(now: Long, total: Long, recordHistory: Boolean = false) {
        withContext(Dispatchers.Main.immediate) {
            if (lastTrafficNow != now) {
                val speed = now.decodeTraffic()
                if (lastTrafficNow == null || speed.upload != lastSpeed.upload) {
                    val (number, unit) = DashboardTraffic.parts(speed.upload)
                    if (binding.uploadSpeedValue != number) binding.uploadSpeedValue = number
                    val suffix = "$unit/s"
                    if (binding.uploadSpeedUnit != suffix) binding.uploadSpeedUnit = suffix
                }
                if (lastTrafficNow == null || speed.download != lastSpeed.download) {
                    val (number, unit) = DashboardTraffic.parts(speed.download)
                    if (binding.downloadSpeedValue != number) binding.downloadSpeedValue = number
                    val suffix = "$unit/s"
                    if (binding.downloadSpeedUnit != suffix) binding.downloadSpeedUnit = suffix
                }
                lastSpeed = speed
                lastTrafficNow = now
            }
            if (lastTrafficTotal != total) {
                val bytes = total.decodeTraffic()
                val forwarded = DashboardTraffic.compact(bytes.total)
                val uploaded = DashboardTraffic.compact(bytes.upload)
                val downloaded = DashboardTraffic.compact(bytes.download)
                // A raw counter can change long before its rounded label does.
                val changed = lastTrafficTotal == null || forwarded != binding.forwarded ||
                    uploaded != binding.uploadTotal || downloaded != binding.downloadTotal
                if (forwarded != binding.forwarded) binding.forwarded = forwarded
                if (uploaded != binding.uploadTotal) binding.uploadTotal = uploaded
                if (downloaded != binding.downloadTotal) binding.downloadTotal = downloaded
                if (changed && shows(DashboardWidget.Traffic)) {
                    setWidget(DashboardWidget.Traffic, forwarded,
                        context.getString(R.string.widget_traffic_count, uploaded, downloaded))
                }
                lastTrafficTotal = total
            }
            if (recordHistory && lastRunning == true && shows(DashboardWidget.Speed)) {
                val at = SystemClock.elapsedRealtime()
                // Events may also request a sample; avoid representing
                // several reads within one second as distinct chart seconds.
                if (speedSampleDue(at)) {
                    if (lastSampleAt >= 0 && at - lastSampleAt > 2500L) {
                        clearTrafficHistory()
                    }
                    lastSampleAt = at
                    binding.uploadChart.append(lastSpeed.upload)
                    binding.downloadChart.append(lastSpeed.download)
                }
            }
        }
    }

    private fun clearTrafficHistory() {
        lastSampleAt = -1L
        binding.uploadChart.clear()
        binding.downloadChart.clear()
    }

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main.immediate) {
            binding.outboundModes.showMode(when (mode) {
                TunnelState.Mode.Rule -> R.id.segment_rule
                TunnelState.Mode.Global -> R.id.segment_global
                TunnelState.Mode.Direct -> R.id.segment_direct
                TunnelState.Mode.Script -> View.NO_ID
            })
        }
    }

    init {
        binding.self = this
        binding.dashHeader.applyDashHeaderScrim()
        binding.hasProfileMeta = false
        binding.hasProfileUsage = false
        binding.canRefreshProfile = false
        binding.proxyGroupCount = "—"
        binding.profileProgress = 0

        binding.uploadChart.setSeriesColor(
            context.resolveThemedColor(R.attr.dashAccent), secondary = true
        )
        binding.downloadChart.setSeriesColor(
            context.resolveThemedColor(R.attr.dashAccent), secondary = false
        )
        binding.forwarded = "0 B"
        binding.uploadSpeedValue = "0"
        binding.uploadSpeedUnit = "B/s"
        binding.downloadSpeedValue = "0"
        binding.downloadSpeedUnit = "B/s"
        binding.uploadTotal = "0 B"
        binding.downloadTotal = "0 B"
    }

    fun setExitProbe(
        title: String, checking: Boolean = false, type: String? = null,
        quality: String? = null, organization: String? = null, score: Int? = null,
        country: String? = null, holdCountry: Boolean = false,
        routeLabel: String? = null,
    ) = status.setExit(title, checking, type, quality, organization, score, country, holdCountry, routeLabel)

    fun setRunningDuration(startedAt: Long?) = status.setDuration(startedAt)

    fun request(request: Request) {
        requests.trySend(request)
    }

    fun requestMode(mode: TunnelState.Mode) {
        requests.trySend(
            when (mode) {
                TunnelState.Mode.Rule -> Request.PatchModeRule
                TunnelState.Mode.Global -> Request.PatchModeGlobal
                TunnelState.Mode.Direct -> Request.PatchModeDirect
                else -> return
            }
        )
    }
}

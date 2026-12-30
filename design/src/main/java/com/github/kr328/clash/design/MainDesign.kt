package com.github.kr328.clash.design

import android.content.Context
import android.graphics.Outline
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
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
import java.util.Locale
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
        OpenProxy,
        RefreshProfile,
        CheckExitIp
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    /**
     * FlClash-style profile card from the real active profile.
     * Rows without real data (no subscription info / no expiry) are
     * hidden instead of showing invented values.
     */
    suspend fun setActiveProfile(profile: Profile?) {
        withContext(Dispatchers.Main) {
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

            val used = (profile?.upload ?: 0L) + (profile?.download ?: 0L)
            val total = profile?.total ?: 0L
            if (total > 1) {
                val percent = (used * 100 / total).coerceIn(0, 100)
                binding.hasProfileUsage = true
                binding.profileUsedPercent = context.getString(
                    R.string.dash_format_used_percent,
                    percent.toInt()
                )
                binding.profileUsage =
                    used.toBytesString() + " / " + total.toBytesString()
                binding.profileProgress =
                    (used * 1000 / total).coerceIn(0, 1000).toInt()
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
        withContext(Dispatchers.Main) {
            if (lastGroupNames == names) return@withContext
            lastGroupNames = names.toList()
            binding.hasProxyGroups = names.isNotEmpty()
            binding.proxyGroupCount = names.size.toString()

            val container = binding.groupChips
            container.removeAllViews()
            val density = context.resources.displayMetrics.density
            // Cap chips so a long group list cannot overflow the card;
            // the count above still shows the real total.
            names.take(6).forEachIndexed { index, name ->
                val chip = TextView(context).apply {
                    text = name.trim().firstOrNull()?.toString() ?: "?"
                    textSize = 15f
                    setTextColor(
                        context.resolveThemedColor(R.attr.dashTextPrimary)
                    )
                    gravity = android.view.Gravity.CENTER
                    includeFontPadding = false
                    setBackgroundResource(R.drawable.bg_dash_chip_unselected)
                }
                val size = (44 * density).toInt()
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
    private var lastMode: TunnelState.Mode? = null

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            val changed = lastRunning != null && lastRunning != running
            lastRunning = running
            binding.clashRunning = running
            if (!running) clearTrafficHistory()

            if (changed) {
                // Short settle pulse on the power button; no looping.
                binding.powerButton.animate().cancel()
                binding.powerButton.scaleX = 1f
                binding.powerButton.scaleY = 1f
                binding.powerButton.animate()
                    .scaleX(1.05f)
                    .scaleY(1.05f)
                    .setDuration(140)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        binding.powerButton.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(180)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    .start()
            }
        }
    }

    private var lastTrafficNow: Long? = null
    private var lastTrafficTotal: Long? = null
    private var lastSampleAt = -1L
    private val trafficUnits = arrayOf("B", "KiB", "MiB", "GiB", "TiB")

    suspend fun setTraffic(now: Long, total: Long, recordHistory: Boolean = false) {
        withContext(Dispatchers.Main) {
            val speed = now.decodeTraffic()
            if (lastTrafficNow != now) {
                lastTrafficNow = now
                val (upValue, upUnit) = compactTrafficParts(speed.upload)
                val (downValue, downUnit) = compactTrafficParts(speed.download)
                binding.uploadSpeedValue = upValue
                binding.uploadSpeedUnit = "$upUnit/s"
                binding.downloadSpeedValue = downValue
                binding.downloadSpeedUnit = "$downUnit/s"
            }
            if (lastTrafficTotal != total) {
                lastTrafficTotal = total
                val bytes = total.decodeTraffic()
                binding.forwarded = compactTraffic(bytes.total)
                binding.uploadTotal = compactTraffic(bytes.upload)
                binding.downloadTotal = compactTraffic(bytes.download)
            }
            if (recordHistory && lastRunning == true) {
                val at = SystemClock.elapsedRealtime()
                // Events may also request a sample; avoid representing
                // several reads within one second as distinct chart seconds.
                if (lastSampleAt < 0 || at - lastSampleAt >= 900L) {
                    if (lastSampleAt >= 0 && at - lastSampleAt > 2500L) {
                        clearTrafficHistory()
                    }
                    lastSampleAt = at
                    binding.uploadChart.append(speed.upload)
                    binding.downloadChart.append(speed.download)
                }
            }
        }
    }

    private fun clearTrafficHistory() {
        lastSampleAt = -1L
        binding.uploadChart.clear()
        binding.downloadChart.clear()
    }

    // Compact single-line traffic, e.g. "0 B", "1.5 KiB", "1024 KiB" -> "1 MiB".
    private fun compactTrafficParts(bytes: Long): Pair<String, String> {
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < trafficUnits.lastIndex) {
            value /= 1024.0
            unit++
        }
        val text = when {
            unit == 0 -> bytes.toString()
            value >= 100.0 -> "%.0f".format(Locale.US, value)
            value >= 10.0 -> "%.1f".format(Locale.US, value).removeSuffix(".0")
            else -> "%.2f".format(Locale.US, value).trimEnd('0').removeSuffix(".")
        }
        return text to trafficUnits[unit]
    }

    private fun compactTraffic(bytes: Long): String {
        val (value, unit) = compactTrafficParts(bytes)
        return "$value $unit"
    }

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main) {
            binding.mode = when (mode) {
                TunnelState.Mode.Direct -> context.getString(R.string.direct_mode)
                TunnelState.Mode.Global -> context.getString(R.string.global_mode)
                TunnelState.Mode.Rule -> context.getString(R.string.rule_mode)
                else -> context.getString(R.string.rule_mode)
            }
            binding.modeRule = mode == TunnelState.Mode.Rule
            binding.modeGlobal = mode == TunnelState.Mode.Global
            binding.modeDirect = mode == TunnelState.Mode.Direct

            if (lastMode != null && lastMode != mode) {
                val selected = when (mode) {
                    TunnelState.Mode.Rule -> binding.segmentRule
                    TunnelState.Mode.Global -> binding.segmentGlobal
                    TunnelState.Mode.Direct -> binding.segmentDirect
                    else -> null
                }
                selected?.let { view ->
                    view.animate().cancel()
                    view.alpha = 0.55f
                    view.scaleX = 0.96f
                    view.scaleY = 0.96f
                    view.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(260)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            lastMode = mode
        }
    }

    init {
        binding.self = this
        binding.dashHeader.applyDashHeaderScrim()
        binding.hasProfileMeta = false
        binding.hasProfileUsage = false
        binding.canRefreshProfile = false
        binding.hasProxyGroups = false
        binding.proxyGroupCount = "0"
        binding.profileProgress = 0

        // Strictly circular power button: clip content and the foreground
        // ripple to the 88dp visual circle inside the 96dp touch box
        // (4dp inset), with no elevation shadow. Without this the scaled
        // pulse was clipped by the parent into flat edges.
        binding.powerButton.apply {
            elevation = 0f
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val inset = (4f * view.resources.displayMetrics.density).toInt()
                    if (view.width <= inset * 2 || view.height <= inset * 2) {
                        outline.setEmpty()
                        return
                    }
                    outline.setOval(
                        inset,
                        inset,
                        view.width - inset,
                        view.height - inset
                    )
                }
            }
            clipToOutline = true
            post { invalidateOutline() }
        }

        binding.colorDashTextSecondary =
            context.resolveThemedColor(R.attr.dashTextSecondary)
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

        // One-shot staggered card entrance (FlClash-like), ~350ms total.
        val cards = listOf(
            binding.statusCard,
            binding.speedCard,
            binding.modeCard,
            binding.profileCard,
            binding.groupsCard,
        )
        val rise = 18f * context.resources.displayMetrics.density
        cards.forEach { card ->
            card.alpha = 0f
            card.translationY = rise
        }
        binding.root.post {
            cards.forEachIndexed { index, card ->
                card.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(index * 45L)
                    .setDuration(300)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        card.alpha = 1f
                        card.translationY = 0f
                    }
                    .start()
            }
        }
    }

    fun setExitProbe(
        title: String? = null, detail: String? = null, checking: Boolean = false,
        type: String? = null, quality: String? = null, score: Int? = null
    ) {
        binding.exitProbeTitle.text = title ?: context.getString(R.string.exit_probe_title)
        binding.exitProbeDetail.text = detail ?: context.getString(R.string.exit_probe_notice)
        binding.exitProbeRow.isEnabled = !checking
        binding.exitProbeBadges.visibility = if (type == null) View.GONE else View.VISIBLE
        binding.exitProbeType.text = type
        binding.exitProbeQuality.text = quality
        val tone = when {
            score == null -> R.attr.dashTextSecondary
            score >= 80 -> R.attr.dashDelayGood
            score >= 50 -> R.attr.dashDelayWarn
            else -> R.attr.dashDelayBad
        }
        val color = context.resolveThemedColor(tone)
        binding.exitProbeQuality.setTextColor(color)
        binding.exitProbeQuality.background = android.graphics.drawable.GradientDrawable().apply {
            setColor((color and 0x00FFFFFF) or 0x20000000)
            cornerRadius = 16f * context.resources.displayMetrics.density
        }
    }

    fun setRunningDuration(startedAt: Long?) {
        val seconds = startedAt?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0) / 1000 }
        binding.runningDuration.text = if (seconds == null) context.getString(R.string.exit_runtime_unknown)
            else context.getString(R.string.exit_runtime, String.format(Locale.ROOT, "%02d:%02d:%02d",
                seconds / 3600, seconds % 3600 / 60, seconds % 60))
    }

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

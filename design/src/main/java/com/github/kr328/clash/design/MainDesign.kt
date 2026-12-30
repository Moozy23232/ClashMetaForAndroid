package com.github.kr328.clash.design

import android.content.Context
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.layoutInflater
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
        OpenProxy,
        OpenProfiles,
        OpenProviders,
        OpenLogs,
        OpenSettings,
        OpenHelp,
        OpenAbout,
        PatchModeRule,
        PatchModeGlobal,
        PatchModeDirect
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    suspend fun setProfileName(name: String?) {
        withContext(Dispatchers.Main) {
            binding.profileName = name
        }
    }

    private var lastRunning: Boolean? = null
    private var lastMode: TunnelState.Mode? = null

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            val changed = lastRunning != null && lastRunning != running
            lastRunning = running
            binding.clashRunning = running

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

    suspend fun setTraffic(now: Long, total: Long) {
        withContext(Dispatchers.Main) {
            binding.forwarded = compactTraffic(total.trafficTotalValue())
            val (upValue, upUnit) = compactTrafficParts(now ushr 32)
            val (downValue, downUnit) = compactTrafficParts(now and 0xFFFFFFFF)
            binding.uploadSpeedValue = upValue
            binding.uploadSpeedUnit = "$upUnit/s"
            binding.downloadSpeedValue = downValue
            binding.downloadSpeedUnit = "$downUnit/s"
            binding.uploadTotal = compactTraffic(total ushr 32)
            binding.downloadTotal = compactTraffic(total and 0xFFFFFFFF)
        }
    }

    private fun Long.trafficTotalValue(): Long =
        (this ushr 32) + (this and 0xFFFFFFFF)

    // Compact single-line traffic, e.g. "0 B", "1.5 KiB", "1024 KiB" -> "1 MiB".
    private fun compactTrafficParts(bytes: Long): Pair<String, String> {
        val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        val text = when {
            unit == 0 -> bytes.toString()
            value >= 100.0 -> "%.0f".format(Locale.US, value)
            value >= 10.0 -> "%.1f".format(Locale.US, value).removeSuffix(".0")
            else -> "%.2f".format(Locale.US, value).trimEnd('0').removeSuffix(".")
        }
        return text to units[unit]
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

    suspend fun setHasProviders(has: Boolean) {
        withContext(Dispatchers.Main) {
            binding.hasProviders = has
        }
    }

    suspend fun showAbout(versionName: String) {
        withContext(Dispatchers.Main) {
            val binding = DesignAboutBinding.inflate(context.layoutInflater).apply {
                this.versionName = versionName
            }

            AlertDialog.Builder(context)
                .setView(binding.root)
                .show()
        }
    }

    init {
        binding.self = this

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
            binding.moreCard,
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

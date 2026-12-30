package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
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

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            binding.clashRunning = running
        }
    }

    suspend fun setTraffic(now: Long, total: Long) {
        withContext(Dispatchers.Main) {
            binding.forwarded = total.trafficTotal()
            binding.uploadSpeed = now.trafficUpload() + "/s"
            binding.downloadSpeed = now.trafficDownload() + "/s"
            binding.uploadTotal = total.trafficUpload()
            binding.downloadTotal = total.trafficDownload()
        }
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

        binding.colorDashTextSecondary =
            context.resolveThemedColor(R.attr.dashTextSecondary)
        binding.forwarded = "0 Bytes"
        binding.uploadSpeed = "0 Bytes/s"
        binding.downloadSpeed = "0 Bytes/s"
        binding.uploadTotal = "0 Bytes"
        binding.downloadTotal = "0 Bytes"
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

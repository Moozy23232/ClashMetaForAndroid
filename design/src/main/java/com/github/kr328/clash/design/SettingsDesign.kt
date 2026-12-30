package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignSettingsBinding
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.applyTabTitle
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root

class SettingsDesign(context: Context) : Design<SettingsDesign.Request>(context) {
    // Enum (not sealed objects) so data-binding generated Java can
    // reference entries as Request.OpenLogs from layout expressions.
    enum class Request {
        StartApp, StartNetwork, StartOverride, StartMetaFeature,
        // Moved here from the dashboard in UI v7.
        OpenProviders, OpenLogs, OpenHelp, OpenAbout,
        // Fork in-app updater.
        CheckUpdate,
    }

    private val binding = DesignSettingsBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)
    }

    /** Embedded as a shell tab page: fixed title, no back arrow. */
    fun setTabTitle() {
        binding.activityBarLayout.applyTabTitle(context, R.string.dash_tools)
    }

    /** Subtitle of the check-update row: current build date + commit. */
    fun setBuildInfo(text: String) {
        binding.buildInfo = text
    }

    fun setUpdateAvailable(available: Boolean) {
        binding.updateAvailable = available
    }

    /** Providers row visibility, mirroring the old dashboard entry. */
    fun setProvidersState(running: Boolean, hasProviders: Boolean) {
        binding.clashRunning = running
        binding.hasProviders = hasProviders
    }

    fun showAbout(versionName: String) {
        val aboutBinding = DesignAboutBinding.inflate(context.layoutInflater).apply {
            this.versionName = versionName
        }

        AlertDialog.Builder(context)
            .setView(aboutBinding.root)
            .show()
    }

    fun request(request: Request) {
        requests.trySend(request)
    }
}
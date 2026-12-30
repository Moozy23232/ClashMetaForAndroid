package com.github.kr328.clash.design

import android.app.LocaleManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignSettingsBinding
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.applyTabTitle
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.service.clash.module.StaticNotificationModule
import com.github.kr328.clash.service.model.AccessControlMode
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SettingsDesign(context: Context) : Design<SettingsDesign.Request>(context) {
    // Enum (not sealed objects) so data-binding generated Java can
    // reference entries as Request.OpenLogs from layout expressions.
    enum class Request {
        StartApp, StartNetwork, StartOverride, StartMetaFeature,
        // Moved here from the dashboard in UI v7.
        OpenRequests, OpenProviders, OpenLogs, OpenHelp, OpenAbout,
        // Fork in-app updater.
        CheckUpdate,
        StartDns, StartAccess, OpenTraffic, OpenLanguage, ChooseTheme, OpenNotifications, ToggleSpeed,
    }

    data class Values(
        val running: Boolean,
        val vpn: Boolean,
        val stack: String,
        val access: AccessControlMode,
        val dns: Boolean?,
        val showSpeed: Boolean,
        val traffic: Long?,
        val providers: Int,
    )

    private val binding = DesignSettingsBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.self = this
        binding.toolLanguage.hide = Build.VERSION.SDK_INT < 33
        binding.toolSpeed.apply {
            titleView.setText(R.string.tools_show_speed)
            summaryView.setText(R.string.tools_when_stopped)
            iconView.setBackgroundResource(R.drawable.ic_widget_status)
            root.isEnabled = false
            switchView.isEnabled = false
            root.setOnClickListener {
                if (it.isEnabled) request(Request.ToggleSpeed)
            }
        }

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

    /** Bind a single, read-back snapshot on entry or after a change. No preference observers. */
    fun refresh(values: Values) {
        val stack = when (values.stack) {
            "system" -> R.string.tun_stack_system
            "gvisor" -> R.string.tun_stack_gvisor
            "mixed" -> R.string.tun_stack_mixed
            "mips" -> R.string.tun_stack_mips
            else -> R.string.unavailable
        }
        binding.clashRunning = values.running
        binding.hasProviders = values.providers > 0
        binding.toolStartNetwork.subtitle = if (values.vpn)
            context.getString(R.string.tools_route_vpn, context.getString(stack))
        else context.getString(R.string.tools_route_proxy)
        binding.toolDns.subtitle = context.getString(R.string.tools_dns_state, context.getString(
            when (values.dns) {
                true -> R.string.enabled
                false -> R.string.disabled
                null -> R.string.tools_use_profile
            }
        ))
        binding.toolAccess.subtitle = context.getString(when (values.access) {
            AccessControlMode.AcceptAll -> R.string.allow_all_apps
            AccessControlMode.AcceptSelected -> R.string.allow_selected_apps
            AccessControlMode.DenySelected -> R.string.deny_selected_apps
        })
        binding.toolTraffic.subtitle = when {
            !values.running -> context.getString(R.string.stopped)
            values.traffic == null -> context.getString(R.string.unavailable)
            else -> context.getString(R.string.tools_run_usage, values.traffic.trafficTotal())
        }
        binding.toolSpeed.apply {
            switchView.isChecked = values.showSpeed
            switchView.isEnabled = !values.running
            root.isEnabled = !values.running
            summaryView.setText(R.string.tools_when_stopped)
            summaryView.visibility = if (values.running) View.VISIBLE else View.GONE
        }
    }

    fun refreshDevice(mode: DarkMode) {
        if (Build.VERSION.SDK_INT >= 33) {
            val locale = context.getSystemService(LocaleManager::class.java)?.applicationLocales
                ?.takeUnless { it.isEmpty }?.get(0)
            binding.toolLanguage.subtitle = locale?.getDisplayName(locale)
                ?: context.getString(R.string.tools_default)
        }
        binding.toolTheme.subtitle = themeLabel(mode)
        binding.toolNotifications.subtitle = context.getString(notificationStatus())
    }

    private fun notificationStatus(): Int {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return R.string.disabled
        if (Build.VERSION.SDK_INT < 26) return R.string.enabled
        val channel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(StaticNotificationModule.CHANNEL_ID) ?: return R.string.tools_not_created
        return if (channel.importance == NotificationManager.IMPORTANCE_NONE)
            R.string.disabled else R.string.enabled
    }

    private fun themeLabel(mode: DarkMode) = context.getString(when (mode) {
        DarkMode.Auto -> R.string.tools_default
        DarkMode.ForceLight -> R.string.always_light
        DarkMode.ForceDark -> R.string.always_dark
    })

    fun chooseTheme(current: DarkMode, choose: (DarkMode) -> Unit) {
        val options = DarkMode.values()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tools_theme)
            .setSingleChoiceItems(options.map(::themeLabel).toTypedArray(), current.ordinal) { dialog, index ->
                dialog.dismiss()
                if (index != current.ordinal) choose(options[index])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun unavailable() {
        binding.hasProviders = false
        val unknown = context.getString(R.string.unavailable)
        binding.toolTraffic.subtitle = unknown
        binding.toolDns.subtitle = unknown
        binding.toolAccess.subtitle = unknown
        binding.toolStartNetwork.subtitle = unknown
        binding.toolSpeed.root.isEnabled = false
        binding.toolSpeed.switchView.isEnabled = false
        binding.toolSpeed.summaryView.apply {
            visibility = View.VISIBLE
            text = unknown
        }
    }

    private var trafficDialog: AlertDialog? = null

    fun closeTraffic() {
        trafficDialog?.dismiss()
        trafficDialog = null
    }

    fun showTraffic(now: Long, total: Long) {
        closeTraffic()
        binding.toolTraffic.subtitle = context.getString(R.string.tools_run_usage, total.trafficTotal())
        trafficDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tools_traffic)
            .setMessage(context.getString(R.string.tools_traffic_snapshot,
                now.trafficUpload(), now.trafficDownload(), total.trafficUpload(),
                total.trafficDownload(), total.trafficTotal()))
            .setPositiveButton(R.string.ok, null)
            .show()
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

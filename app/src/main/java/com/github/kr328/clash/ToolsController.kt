package com.github.kr328.clash

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.design.AppSettingsDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.SettingsDesign
import com.github.kr328.clash.design.SettingsDesign.Request
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.AppUpdater
import com.github.kr328.clash.util.ApplicationObserver
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Both the shell and standalone tools use the original activities and storage. */
internal fun toolDestination(context: Context, request: Request, capturing: Boolean): Intent? =
    when (request) {
        Request.StartApp -> Intent(context, AppSettingsActivity::class.java)
        Request.StartNetwork -> Intent(context, NetworkSettingsActivity::class.java)
        Request.StartAccess -> Intent(context, AccessControlActivity::class.java)
        Request.StartOverride, Request.StartDns -> Intent(context, OverrideSettingsActivity::class.java)
            .apply {
                if (request == Request.StartDns) putExtra(OverrideSettingsActivity.EXTRA_FOCUS_DNS, true)
            }
        Request.StartMetaFeature -> Intent(context, MetaFeatureSettingsActivity::class.java)
        Request.OpenRequests -> Intent(context, RequestsActivity::class.java)
        Request.OpenProviders -> Intent(context, ProvidersActivity::class.java)
        Request.OpenLogs -> Intent(context, if (capturing) LogcatActivity::class.java else LogsActivity::class.java)
        Request.OpenHelp -> Intent(context, HelpActivity::class.java)
        Request.OpenLanguage -> if (Build.VERSION.SDK_INT >= 33) {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:${context.packageName}"))
        } else null
        Request.OpenTraffic, Request.OpenAbout, Request.CheckUpdate, Request.ChooseTheme,
        Request.OpenNotifications, Request.ToggleSpeed -> null
    }

internal class ToolsController(
    private val activity: BaseActivity<*>,
    private val settings: SettingsDesign,
    private val ui: UiStore,
    private val running: () -> Boolean,
    private val visible: () -> Boolean,
) {
    private val service by lazy { ServiceStore(activity) }
    private var refreshJob: Job? = null
    private var trafficJob: Job? = null

    fun leave() {
        refreshJob?.cancel()
        trafficJob?.cancel()
        settings.closeTraffic()
    }

    fun refresh() {
        leave()
        if (!visible()) return
        val started = running()
        // System settings are available even if the remote service is still connecting.
        settings.refreshDevice(ui.darkMode)
        refreshJob = activity.launch {
            val state = try {
                withClash {
                    SettingsDesign.Values(
                        running = started,
                        vpn = ui.enableVpn,
                        stack = service.tunStackMode,
                        access = service.accessControlMode,
                        dns = queryOverride(Clash.OverrideSlot.Persist).dns.enable,
                        showSpeed = service.dynamicNotification,
                        traffic = if (started) queryTrafficTotal() else null,
                        providers = if (started) queryProviders().size else 0,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (visible() && started == running()) settings.unavailable()
                return@launch
            }
            if (visible() && started == running()) settings.refresh(state)
        }
    }

    suspend fun handle(request: Request) {
        if (!visible()) return
        if (request == Request.OpenProviders && !running()) return
        val intent = toolDestination(activity, request, request == Request.OpenLogs && LogcatService.running)
        if (intent != null) {
            try {
                activity.startActivity(intent)
            } catch (error: ActivityNotFoundException) {
                if (request != Request.OpenLanguage) throw error
                toast(R.string.tools_app_language_missing)
            } catch (error: SecurityException) {
                if (request != Request.OpenLanguage) throw error
                toast(R.string.tools_app_language_missing)
            }
            return
        }
        when (request) {
            Request.ChooseTheme -> settings.chooseTheme(ui.darkMode) { mode ->
                ui.darkMode = mode
                ApplicationObserver.createdActivities.forEach { it.recreate() }
            }
            Request.OpenNotifications -> AppSettingsDesign.openNotificationSettings(activity)
            Request.ToggleSpeed -> {
                if (!running()) withContext(Dispatchers.IO) {
                    service.dynamicNotification = !service.dynamicNotification
                }
                refresh()
            }
            Request.OpenTraffic -> inspectTraffic()
            Request.OpenAbout -> {
                val version = withContext(Dispatchers.IO) {
                    activity.packageManager.getPackageInfo(activity.packageName, 0).versionName +
                        "\n" + Bridge.nativeCoreVersion().replace("_", "-")
                }
                if (visible()) settings.showAbout(version)
            }
            Request.CheckUpdate -> activity.launch { AppUpdater.manualCheck(activity) }
            else -> Unit
        }
    }

    private fun inspectTraffic() {
        if (!running()) {
            toast(R.string.dash_requires_running)
            return
        }
        trafficJob?.cancel()
        trafficJob = activity.launch {
            try {
                val (speed, total) = withClash { queryTrafficNow() to queryTrafficTotal() }
                if (visible() && running()) settings.showTraffic(speed, total)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (visible()) toast(R.string.tools_traffic_missing)
            }
        }
    }

    private fun toast(text: Int) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}

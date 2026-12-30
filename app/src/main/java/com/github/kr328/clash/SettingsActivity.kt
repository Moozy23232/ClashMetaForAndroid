package com.github.kr328.clash

import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.bridge.Bridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.github.kr328.clash.design.SettingsDesign
import com.github.kr328.clash.util.AppUpdater
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

class SettingsActivity : BaseActivity<SettingsDesign>() {
    override suspend fun main() {
        val design = SettingsDesign(this).apply {
            setBuildInfo(AppUpdater.buildInfoText(this@SettingsActivity))
        }

        setContentDesign(design)
        launch { AppUpdater.observeBadge(design::setUpdateAvailable) }

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    if (it == Event.ActivityStart && activityStarted) {
                        launch { AppUpdater.autoCheck(this@SettingsActivity) }
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        SettingsDesign.Request.StartApp ->
                            startActivity(AppSettingsActivity::class.intent)
                        SettingsDesign.Request.StartNetwork ->
                            startActivity(NetworkSettingsActivity::class.intent)
                        SettingsDesign.Request.StartOverride ->
                            startActivity(OverrideSettingsActivity::class.intent)
                        SettingsDesign.Request.StartMetaFeature ->
                            startActivity(MetaFeatureSettingsActivity::class.intent)
                        SettingsDesign.Request.OpenProviders ->
                            startActivity(ProvidersActivity::class.intent)
                        SettingsDesign.Request.OpenLogs -> {
                            if (LogcatService.running) {
                                startActivity(LogcatActivity::class.intent)
                            } else {
                                startActivity(LogsActivity::class.intent)
                            }
                        }
                        SettingsDesign.Request.OpenHelp ->
                            startActivity(HelpActivity::class.intent)
                        SettingsDesign.Request.OpenAbout ->
                            design.showAbout(queryAppVersionName())
                        SettingsDesign.Request.CheckUpdate ->
                            launch { AppUpdater.manualCheck(this@SettingsActivity) }
                    }
                }
            }
        }
    }

    private suspend fun queryAppVersionName(): String {
        return withContext(Dispatchers.IO) {
            packageManager.getPackageInfo(packageName, 0).versionName + "\n" +
                    Bridge.nativeCoreVersion().replace("_", "-")
        }
    }
}
package com.github.kr328.clash

import com.github.kr328.clash.design.SettingsDesign
import com.github.kr328.clash.util.AppUpdater
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

class SettingsActivity : BaseActivity<SettingsDesign>() {
    override suspend fun main() {
        val design = SettingsDesign(this).apply {
            setBuildInfo(AppUpdater.buildInfoText(this@SettingsActivity))
        }
        val tools = ToolsController(this, design, uiStore, { clashRunning }, { activityStarted })
        setContentDesign(design)
        tools.refresh()
        launch { AppUpdater.observeBadge(design::setUpdateAvailable) }

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    if (it == Event.ActivityStart && activityStarted) {
                        launch { AppUpdater.autoCheck(this@SettingsActivity) }
                    }
                    when (it) {
                        Event.ActivityStop -> tools.leave()
                        Event.ActivityStart, Event.ClashStart, Event.ClashStop, Event.ServiceRecreated,
                        Event.ProfileChanged, Event.ProfileLoaded -> tools.refresh()
                        else -> Unit
                    }
                }
                design.requests.onReceive { tools.handle(it) }
            }
        }
    }
}

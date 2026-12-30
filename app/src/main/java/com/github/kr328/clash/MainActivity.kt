package com.github.kr328.clash

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.ProfilesDesign
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.SettingsDesign
import com.github.kr328.clash.design.ShellDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.view.DashboardWidget
import com.github.kr328.clash.design.view.HorizontalScrollableHost
import com.github.kr328.clash.util.loadLocalWidgets
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.util.AppUpdater
import com.github.kr328.clash.util.DashboardShortcuts
import com.github.kr328.clash.util.ExitIpController
import com.github.kr328.clash.util.OfflineGroup
import com.github.kr328.clash.util.loadOfflineGroups
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.github.kr328.clash.design.R as DesignR

/**
 * Single-activity shell: dashboard / proxy / profiles / tools are swipeable
 * tab pages (FlClash style) instead of separate activities. The standalone
 * ProxyActivity / ProfilesActivity / SettingsActivity remain for external
 * entry points. Each page only refreshes while it is the selected tab.
 */
class MainActivity : BaseActivity<ShellDesign>() {
    private var dashboardPage: MainDesign? = null
    private var proxyDesign: ProxyDesign? = null
    private var shell: ShellDesign? = null

    private var exitIp: ExitIpController? = null
    private var shortcuts: DashboardShortcuts? = null

    override fun onStop() {
        // Do not wait for the event loop, which may be busy with a binder call.
        exitIp?.setForeground(false)
        shortcuts?.close()
        super.onStop()
    }

    override suspend fun main() {
        // Pages scroll under the floating glass bottom nav; reserve its
        // height as bottom padding so content can scroll clear of it.
        val bottomOverlay = ShellDesign.bottomOverlayHeight(this)
        val dashboard = MainDesign(this).apply {
            surface.bottomOverlay = bottomOverlay
        }
        dashboardPage = dashboard
        val profiles = ProfilesDesign(this).apply {
            setTabTitle()
            surface.bottomOverlay = bottomOverlay
        }
        val settings = SettingsDesign(this).apply {
            setTabTitle()
            surface.bottomOverlay = bottomOverlay
            setBuildInfo(AppUpdater.buildInfoText(this@MainActivity))
        }
        val shell = ShellDesign(this).also { this.shell = it }
        shell.bindSnackbars(dashboard, profiles, settings)

        shell.setPageView(ShellDesign.TAB_DASHBOARD, dashboard.root)
        shell.setPageView(ShellDesign.TAB_PROFILES, profiles.root)
        shell.setPageView(ShellDesign.TAB_TOOLS, settings.root)

        setContentDesign(shell)

        val statusClient = StatusClient(this)
        val exit = ExitIpController(this, dashboard, uiStore, statusClient) { clashRunning }
        exitIp = exit
        var powerTimeout: Job? = null
        fun finishPowerRequest() {
            powerTimeout?.cancel()
            powerTimeout = null
            dashboard.finishPowerRequest(clashRunning)
        }

        var runningSince: Long? = null
        suspend fun refreshRunningDuration() {
            val vpn = dashboard.shows(DashboardWidget.Vpn)
            val runtime = if (clashRunning && (dashboard.durationVisible || vpn)) {
                withContext(Dispatchers.IO) { statusClient.runtimeStatus()?.takeIf { it.running } }
            } else null
            runningSince = runtime?.startedAt
            dashboard.setRunningDuration(runningSince)
            if (vpn) {
                val ready = if (!clashRunning) false else runtime?.vpnReady
                dashboard.setWidget(DashboardWidget.Vpn, ready?.let {
                    getString(if (it) DesignR.string.widget_vpn_ready else DesignR.string.widget_vpn_idle)
                }, getString(DesignR.string.widget_vpn_config,
                    getString(if (uiStore.enableVpn) DesignR.string.enabled else DesignR.string.disabled)))
            }
        }

        // ---- Proxy page (recreated when the group list changes) ----
        val proxyRequests = Channel<ProxyDesign.Request>(Channel.UNLIMITED)
        val reloadLock = Semaphore(10)
        var proxyNames: List<String> = emptyList()
        var proxyStates: List<ProxyState> = emptyList()
        var proxyForwarder: Job? = null
        var proxyOffline = false
        var offlineGroups: List<OfflineGroup> = emptyList()
        data class OfflineCacheKey(val uuid: UUID, val updatedAt: Long, val modified: Long, val size: Long)
        var offlineCacheKey: OfflineCacheKey? = null
        var offlineCache: List<OfflineGroup> = emptyList()

        // While the core is stopped, preview the active profile's groups
        // parsed from its config.yaml (read-only, no fake delay/selection).
        suspend fun loadOffline(): List<OfflineGroup> {
            val active = withProfile { queryActive() }
            if (active == null || !active.imported) {
                offlineCacheKey = null
                offlineCache = emptyList()
                return emptyList()
            }

            val file = filesDir.resolve("imported")
                .resolve(active.uuid.toString())
                .resolve("config.yaml")

            return withContext(Dispatchers.IO) {
                val key = OfflineCacheKey(active.uuid, active.updatedAt, file.lastModified(), file.length())
                if (offlineCacheKey == key) return@withContext offlineCache
                val parsed = loadOfflineGroups(file, getString(DesignR.string.proxy_offline_provider_nodes))
                // Avoid caching a read that raced with a profile rewrite.
                if (file.lastModified() == key.modified && file.length() == key.size) {
                    offlineCacheKey = key
                    offlineCache = parsed
                } else {
                    offlineCacheKey = null
                    offlineCache = emptyList()
                }
                parsed
            }
        }

        val panels = DashboardShortcuts(this, this, uiStore, { clashRunning }, ::loadOffline,
            exit.refresh::selected)
        shortcuts = panels

        suspend fun ensureProxyPage(reload: Boolean) {
            val running = clashRunning
            val mode = withClash { queryOverride(Clash.OverrideSlot.Session).mode }
            val offline = if (running) emptyList() else loadOffline()
            val names = if (running) {
                withClash {
                    queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                }
            } else {
                offline.map { it.name }
            }
            val offlineMode = !running && names.isNotEmpty()
            var created = false

            if (proxyDesign == null || names != proxyNames ||
                offlineMode != proxyOffline
            ) {
                created = true
                proxyNames = names
                proxyOffline = offlineMode
                offlineGroups = offline
                proxyStates = List(names.size) {
                    ProxyState(if (offlineMode) "" else "?")
                }

                val design = ProxyDesign(this, mode, names, uiStore, offlineMode)
                    .apply {
                        setTabTitle()
                        surface.bottomOverlay = bottomOverlay
                    }
                proxyDesign?.closeSearch()
                proxyDesign = design
                shell.bindSnackbars(design)

                val host = HorizontalScrollableHost(this).apply {
                    canConsumeSwipe = { x, y, dx ->
                        design.canConsumeHorizontalSwipe(x, y, dx)
                    }
                    addView(
                        design.root,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                }
                shell.setPageView(ShellDesign.TAB_PROXY, host)

                proxyForwarder?.cancel()
                proxyForwarder = launch {
                    for (request in design.requests) {
                        proxyRequests.send(request)
                    }
                }
            }

            if (!running) {
                // Refresh cached members even when group names are unchanged
                // (e.g. the active profile was edited while stopped).
                offlineGroups = offline
            }

            if (reload || created) {
                if (proxyOffline) {
                    val design = proxyDesign
                    if (design != null) {
                        offlineGroups.forEachIndexed { idx, group ->
                            if (idx in proxyStates.indices) {
                                design.updateGroup(
                                    idx,
                                    group.members,
                                    // Selectable so taps reach the design,
                                    // which toasts "start Clash first".
                                    true,
                                    proxyStates[idx],
                                    emptyMap()
                                )
                            }
                        }
                    }
                } else if (reload) {
                    proxyDesign?.requests?.trySend(ProxyDesign.Request.ReloadAll)
                }
            }
        }

        // Real group names for the dashboard strategy-group card:
        // live groups while running, offline-parsed groups while stopped.
        suspend fun refreshDashboardGroups() {
            if (!dashboard.shows(DashboardWidget.Groups)) return
            val names = if (clashRunning) {
                withClash {
                    queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                }
            } else {
                loadOffline().map { it.name }
            }
            dashboard.setProxyGroups(names)
        }

        suspend fun onTabSelected(tab: Int) {
            if (tab != ShellDesign.TAB_PROXY) proxyDesign?.closeSearch()
            if (tab != ShellDesign.TAB_DASHBOARD) panels.close()
            when (tab) {
                ShellDesign.TAB_DASHBOARD -> {
                    dashboard.fetch(settings)
                    refreshDashboardGroups()
                    dashboard.loadLocalWidgets()
                }
                ShellDesign.TAB_PROXY -> ensureProxyPage(reload = true)
                ShellDesign.TAB_PROFILES -> profiles.fetch()
                ShellDesign.TAB_TOOLS -> dashboard.fetch(settings)
                else -> Unit
            }
        }

        dashboard.fetch(settings)
        exit.refresh.clear()
        refreshRunningDuration()
        refreshDashboardGroups()
        if (dashboard.shows(DashboardWidget.Groups) || shell.currentTab == ShellDesign.TAB_PROXY) {
            ensureProxyPage(reload = false)
        }
        profiles.fetch()

        launch {
            AppUpdater.observeBadge { available ->
                settings.setUpdateAvailable(available)
                shell.setUpdateAvailable(available)
            }
        }

        val dashboardTicker = ticker(TimeUnit.SECONDS.toMillis(1))
        val profilesTicker = ticker(TimeUnit.MINUTES.toMillis(1))

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    if (it == Event.ActivityStart && activityStarted) {
                        launch { AppUpdater.autoCheck(this@MainActivity) }
                    }
                    when (it) {
                        Event.ActivityStart,
                        Event.ServiceRecreated,
                        Event.ClashStop, Event.ClashStart,
                        Event.ProfileLoaded, Event.ProfileChanged -> {
                            if (it != Event.ActivityStart) panels.close()
                            when (it) {
                                Event.ActivityStart -> if (activityStarted) {
                                    exit.setForeground(true)
                                    if (shell.currentTab == ShellDesign.TAB_DASHBOARD) dashboard.loadLocalWidgets()
                                }
                                Event.ClashStart, Event.ClashStop -> {
                                    finishPowerRequest()
                                    exit.refresh.serviceChanged(clashRunning)
                                }
                                Event.ServiceRecreated -> exit.refresh.routeChanged()
                                // The core broadcasts ProfileLoaded only after applying
                                // the active profile, overrides and saved selectors.
                                Event.ProfileLoaded -> if (clashRunning) exit.refresh.routeChanged()
                                else -> Unit
                            }
                            refreshRunningDuration()
                            offlineCacheKey = null
                            offlineCache = emptyList()
                            dashboard.fetch(settings)
                            refreshDashboardGroups()
                            if (shell.currentTab == ShellDesign.TAB_PROXY) {
                                ensureProxyPage(reload = true)
                            }
                            if (shell.currentTab == ShellDesign.TAB_PROFILES ||
                                (activityStarted && it == Event.ProfileChanged && dashboard.shows(DashboardWidget.Profile))) {
                                profiles.fetch()
                            }
                        }
                        else -> Unit
                    }
                }
                shell.tabChanges.onReceive {
                    onTabSelected(it)
                }
                dashboard.requests.onReceive {
                    when (it) {
                        MainDesign.Request.DashboardChanged -> {
                            refreshRunningDuration()
                            dashboard.fetch(settings)
                            refreshDashboardGroups()
                            if (activityStarted) dashboard.loadLocalWidgets()
                        }
                        MainDesign.Request.NetworkSettings -> startActivity(NetworkSettingsActivity::class.intent)
                        MainDesign.Request.RefreshLocalWidgets -> dashboard.loadLocalWidgets()
                        MainDesign.Request.CheckExitIp -> exit.tap()
                        MainDesign.Request.ExitIpDetails -> exit.showDetails()
                        MainDesign.Request.ToggleStatus -> {
                            val target = dashboard.pendingPowerTarget ?: return@onReceive
                            if (target == clashRunning || !activityStarted) {
                                finishPowerRequest()
                                return@onReceive
                            }
                            exit.refresh.clear()
                            val sent = if (target) dashboard.startClash(shell) else {
                                stopClashService()
                                true
                            }
                            if (!sent) {
                                finishPowerRequest()
                                exit.refresh.routeChanged()
                            } else {
                                // Release the input lock if the broadcast is lost. Never
                                // infer that the requested state was actually reached.
                                powerTimeout = launch {
                                    delay(10_000L)
                                    dashboard.finishPowerRequest(clashRunning)
                                    exit.refresh.routeChanged()
                                }
                            }
                        }
                        MainDesign.Request.OpenProfiles -> if (activityStarted &&
                            shell.currentTab == ShellDesign.TAB_DASHBOARD) {
                            panels.profile({ shell.selectTab(ShellDesign.TAB_PROFILES) }) {
                                profiles.requests.trySend(it)
                            }
                        }
                        MainDesign.Request.SwitchProfile -> if (activityStarted &&
                            shell.currentTab == ShellDesign.TAB_DASHBOARD) {
                            panels.switchProfile({ shell.selectTab(ShellDesign.TAB_PROFILES) }) {
                                profiles.requests.trySend(it)
                            }
                        }
                        MainDesign.Request.OpenProxy -> if (activityStarted &&
                            shell.currentTab == ShellDesign.TAB_DASHBOARD) {
                            panels.groups { shell.selectTab(ShellDesign.TAB_PROXY) }
                        }
                        MainDesign.Request.RefreshProfile -> {
                            val active = withProfile { queryActive() }
                            if (active != null && active.imported &&
                                active.type != Profile.Type.File
                            ) {
                                withProfile { update(active.uuid) }
                            }
                        }
                        MainDesign.Request.PatchModeRule,
                        MainDesign.Request.PatchModeGlobal,
                        MainDesign.Request.PatchModeDirect -> {
                            val mode = when (it) {
                                MainDesign.Request.PatchModeGlobal ->
                                    com.github.kr328.clash.core.model.TunnelState.Mode.Global
                                MainDesign.Request.PatchModeDirect ->
                                    com.github.kr328.clash.core.model.TunnelState.Mode.Direct
                                else ->
                                    com.github.kr328.clash.core.model.TunnelState.Mode.Rule
                            }

                            if (clashRunning) {
                                val changed = withClash {
                                    val o = queryOverride(Clash.OverrideSlot.Session)
                                    if (o.mode == mode) return@withClash false
                                    o.mode = mode
                                    patchOverride(Clash.OverrideSlot.Session, o)
                                    true
                                }
                                if (changed) exit.refresh.clear()

                                dashboard.setMode(mode)
                            } else {
                                dashboard.showToast(
                                    DesignR.string.dash_requires_running,
                                    ToastDuration.Long
                                )
                            }
                        }
                    }
                }
                proxyRequests.onReceive { request ->
                    val design = proxyDesign ?: return@onReceive
                    val names = proxyNames
                    val states = proxyStates
                    val unorderedStates =
                        names.indices.map { idx -> names[idx] to states[idx] }.toMap()

                    when (request) {
                        ProxyDesign.Request.ReLaunch -> {
                            proxyDesign = null
                            ensureProxyPage(reload = true)
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.Reload -> {
                            if (proxyOffline) {
                                val group = offlineGroups.getOrNull(request.index)
                                if (group != null) {
                                    design.updateGroup(
                                        request.index,
                                        group.members,
                                        true,
                                        states[request.index],
                                        emptyMap()
                                    )
                                }
                            } else if (request.index in names.indices) {
                                val state = states[request.index]
                                val before = state.now
                                launch {
                                    val group = reloadLock.withPermit {
                                        withClash {
                                            queryProxyGroup(
                                                names[request.index],
                                                uiStore.proxySort
                                            )
                                        }
                                    }
                                    // An earlier reload must not undo a newer tap.
                                    if (state.now != before || proxyDesign !== design) return@launch
                                    state.now = group.now

                                    design.updateGroup(
                                        request.index,
                                        group.proxies,
                                        group.type == "Selector",
                                        state,
                                        unorderedStates
                                    )
                                }
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            if (proxyOffline) return@onReceive
                            if (request.index in names.indices) {
                                val state = states[request.index]
                                val previous = state.now
                                val accepted = withClash {
                                    patchSelector(names[request.index], request.name)
                                }
                                exit.refresh.selected(previous, request.name, accepted)
                                if (accepted) state.now = request.name
                                design.requestRedrawVisible()
                            }
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            if (proxyOffline) return@onReceive
                            if (request.index in names.indices) {
                                launch {
                                    withClash {
                                        healthCheck(names[request.index])
                                    }

                                    design.requests.send(
                                        ProxyDesign.Request.Reload(request.index)
                                    )
                                }
                            }
                        }
                        is ProxyDesign.Request.UrlTestNode -> {
                            if (proxyOffline) return@onReceive
                            design.markNodeTesting(request.index, request.name)
                            design.requestRedrawVisible()

                            launch {
                                withClash {
                                    healthCheck(request.name)
                                }

                                design.requests.send(
                                    ProxyDesign.Request.Reload(request.index)
                                )
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            design.showModeSwitchTips()
                            val changed = withClash {
                                val o = queryOverride(Clash.OverrideSlot.Session)
                                if (o.mode == request.mode) return@withClash false
                                o.mode = request.mode
                                patchOverride(Clash.OverrideSlot.Session, o)
                                true
                            }
                            if (changed && clashRunning) exit.refresh.clear()
                            request.mode?.let { dashboard.setMode(it) }
                        }
                    }
                }
                profiles.requests.onReceive {
                    when (it) {
                        ProfilesDesign.Request.Create ->
                            startActivity(NewProfileActivity::class.intent)
                        ProfilesDesign.Request.UpdateAll ->
                            withProfile {
                                try {
                                    queryAll().forEach { p ->
                                        if (p.imported && p.type != Profile.Type.File)
                                            update(p.uuid)
                                    }
                                } finally {
                                    withContext(Dispatchers.Main) {
                                        profiles.finishUpdateAll()
                                    }
                                }
                            }
                        is ProfilesDesign.Request.Update ->
                            withProfile { update(it.profile.uuid) }
                        is ProfilesDesign.Request.Delete ->
                            withProfile { delete(it.profile.uuid) }
                        is ProfilesDesign.Request.Edit ->
                            startActivity(
                                PropertiesActivity::class.intent.setUUID(it.profile.uuid)
                            )
                        is ProfilesDesign.Request.Active -> {
                            if (it.profile.imported) {
                                if (clashRunning) exit.refresh.clear()
                                withProfile { setActive(it.profile) }
                            } else {
                                profiles.requestSave(it.profile)
                            }
                        }
                        is ProfilesDesign.Request.Duplicate -> {
                            val uuid = withProfile { clone(it.profile.uuid) }

                            startActivity(
                                PropertiesActivity::class.intent.setUUID(uuid)
                            )
                        }
                        is ProfilesDesign.Request.ShareQrCode ->
                            profiles.showProfileQrCode(it.profile)
                    }
                }
                settings.requests.onReceive {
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
                            settings.showAbout(queryAppVersionName())
                        SettingsDesign.Request.CheckUpdate ->
                            launch { AppUpdater.manualCheck(this@MainActivity) }
                    }
                }
                // Traffic ticker only while the dashboard tab is visible.
                if (clashRunning &&
                    activityStarted &&
                    shell.currentTab == ShellDesign.TAB_DASHBOARD &&
                    (dashboard.durationVisible || dashboard.shows(DashboardWidget.Speed) ||
                        dashboard.shows(DashboardWidget.Traffic))
                ) {
                    dashboardTicker.onReceive {
                        if (dashboard.durationVisible) dashboard.setRunningDuration(runningSince)
                        dashboard.fetchTraffic()
                    }
                }
                // Elapsed-time ticker only while the profiles tab is visible.
                if (activityStarted &&
                    shell.currentTab == ShellDesign.TAB_PROFILES
                ) {
                    profilesTicker.onReceive {
                        profiles.updateElapsed()
                    }
                }
            }
        }
    }

    private suspend fun MainDesign.fetch(settings: SettingsDesign) {
        setClashRunning(clashRunning)

        if (shows(DashboardWidget.Outbound)) setMode(withClash { queryTunnelState().mode })
        val providers = withClash {
            queryProviders()
        }

        settings.setProvidersState(clashRunning, providers.isNotEmpty())

        if (clashRunning)
            fetchTraffic()
        else
            setTraffic(0, 0)

        withProfile {
            setActiveProfile(queryActive())
        }
    }

    private suspend fun MainDesign.fetchTraffic() {
        val speed = shows(DashboardWidget.Speed)
        if (!speed && !shows(DashboardWidget.Traffic)) return
        val (now, total) = withClash {
            (if (speed) queryTrafficNow() else 0L) to queryTrafficTotal()
        }

        setTraffic(
            now, total,
            recordHistory = activityStarted && shell?.currentTab == ShellDesign.TAB_DASHBOARD
        )
    }

    private suspend fun ProfilesDesign.fetch() {
        val loaded = withProfile { queryAll() }
        dashboardPage?.setProfileAlternatives(loaded.count { it.imported } > 1)
        patchProfiles(loaded)
    }

    private suspend fun MainDesign.startClash(shell: ShellDesign): Boolean {
        val active = withProfile { queryActive() }

        if (active == null || !active.imported) {
            showToast(DesignR.string.no_profile_selected, ToastDuration.Long) {
                setAction(DesignR.string.profiles) {
                    shell.selectTab(ShellDesign.TAB_PROFILES)
                }
            }

            return false
        }

        return try {
            val vpnRequest = startClashService() ?: return true
            val result = startActivityForResult(
                ActivityResultContracts.StartActivityForResult(),
                vpnRequest
            )
            result.resultCode == RESULT_OK && startClashService() == null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            design?.showToast(DesignR.string.unable_to_start_vpn, ToastDuration.Long)
            false
        }
    }

    private suspend fun queryAppVersionName(): String {
        return withContext(Dispatchers.IO) {
            packageManager.getPackageInfo(packageName, 0).versionName + "\n" +
                    Bridge.nativeCoreVersion().replace("_", "-")
        }
    }

    override fun onProfileUpdateCompleted(uuid: UUID?) {
        if (uuid == null)
            return
        launch {
            var name: String? = null
            withProfile {
                name = queryByUUID(uuid)?.name
            }
            design?.showToast(
                getString(DesignR.string.toast_profile_updated_complete, name),
                ToastDuration.Long
            )
        }
    }

    override fun onProfileUpdateFailed(uuid: UUID?, reason: String?) {
        if (uuid == null)
            return
        launch {
            var name: String? = null
            withProfile {
                name = queryByUUID(uuid)?.name
            }
            design?.showToast(
                getString(DesignR.string.toast_profile_updated_failed, name, reason),
                ToastDuration.Long
            ) {
                setAction(DesignR.string.edit) {
                    startActivity(PropertiesActivity::class.intent.setUUID(uuid))
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val shell = this.shell
        if (shell?.currentTab == ShellDesign.TAB_PROXY && proxyDesign?.closeSearch() == true) return
        if (shell != null && shell.currentTab != ShellDesign.TAB_DASHBOARD) {
            shell.selectTab(ShellDesign.TAB_DASHBOARD)
        } else if (dashboardPage?.cancelEditing() != true) {
            super.onBackPressed()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val requestPermissionLauncher =
                registerForActivityResult(RequestPermission()
                ) { isGranted: Boolean ->
                }
            if (ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setupShortcuts()
    }

    private fun setupShortcuts() {
        // Skip dynamic shortcut setup when the app icon is hidden.
        if (uiStore.hideAppIcon) return

        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_ANIMATION

        val toggle = ShortcutInfoCompat.Builder(this, "toggle_clash")
            .setShortLabel(getString(DesignR.string.shortcut_toggle_short))
            .setLongLabel(getString(DesignR.string.shortcut_toggle_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_all))
            .setIntent(
                Intent(Intents.ACTION_TOGGLE_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(0)
            .build()

        val start = ShortcutInfoCompat.Builder(this, "start_clash")
            .setShortLabel(getString(DesignR.string.shortcut_start_short))
            .setLongLabel(getString(DesignR.string.shortcut_start_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_on))
            .setIntent(
                Intent(Intents.ACTION_START_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(1)
            .build()

        val stop = ShortcutInfoCompat.Builder(this, "stop_clash")
            .setShortLabel(getString(DesignR.string.shortcut_stop_short))
            .setLongLabel(getString(DesignR.string.shortcut_stop_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_off))
            .setIntent(
                Intent(Intents.ACTION_STOP_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(2)
            .build()

        ShortcutManagerCompat.setDynamicShortcuts(this, listOf(toggle, start, stop))
    }
}

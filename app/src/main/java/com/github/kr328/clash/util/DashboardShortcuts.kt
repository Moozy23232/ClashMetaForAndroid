package com.github.kr328.clash.util

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.WindowManager
import android.widget.FrameLayout
import com.github.kr328.clash.design.ProfilesDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.design.util.toString
import com.github.kr328.clash.design.view.DashboardProfileChoice
import com.github.kr328.clash.design.view.DashboardSheet
import com.github.kr328.clash.design.view.DashboardPeekHost
import com.github.kr328.clash.design.view.ProfileSwitcherSheet
import com.github.kr328.clash.design.view.inDisplayOrder
import com.github.kr328.clash.design.view.GroupAction
import com.github.kr328.clash.design.view.GroupQuickSheet
import com.github.kr328.clash.design.view.ProfileQuickSheet
import com.github.kr328.clash.design.view.QuickGroup
import com.github.kr328.clash.design.view.QuickProfile
import com.github.kr328.clash.service.model.Profile
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Short-lived dialogs. Opening either one never starts Clash or initiates a delay test. */
internal class DashboardShortcuts(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val store: UiStore,
    private val running: () -> Boolean,
    private val loadOffline: suspend () -> List<OfflineGroup>,
    selected: (String, String, Boolean) -> Unit,
) {
    private var dialog: AppBottomSheetDialog? = null
    private var loading: Job? = null
    private var selection: Job? = null
    private val actions = QuickGroupActions(
        select = { group, node -> withClash { patchSelector(group, node) } },
        test = { group, node ->
            checkDelay(group, node)?.let { problem ->
                if (dialog?.isShowing == true && running())
                    android.widget.Toast.makeText(activity, problem.messageId, android.widget.Toast.LENGTH_SHORT).show()
            }
        },
        selected = selected,
    )

    fun close() {
        loading?.cancel()
        loading = null
        val old = dialog
        dialog = null
        old?.dismiss()
    }

    private fun show(view: DashboardSheet) {
        val compact = view is ProfileQuickSheet || view is GroupQuickSheet
        val sheet = AppBottomSheetDialog(activity, startExpanded = !compact)
        dialog = sheet
        sheet.setContentView(if (compact) DashboardPeekHost(view, sheet.behavior) else view)
        sheet.setOnDismissListener {
            if (dialog === sheet) {
                dialog = null
                loading?.cancel()
                loading = null
            }
        }
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.show()
        val radius = 38f * activity.resources.displayMetrics.density
        sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)?.background =
            GradientDrawable().apply {
                setColor(activity.resolveThemedColor(R.attr.dashCard))
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
    }

    private fun open(fallback: () -> Unit, load: suspend () -> Unit) {
        close()
        loading = scope.launch {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                close()
                fallback()
            }
        }
    }

    fun profile(all: () -> Unit, send: (ProfilesDesign.Request) -> Unit) = open(all) {
        val profile = withProfile { queryActive() }
        if (profile == null) {
            all()
            return@open
        }
        val info = withContext(Dispatchers.IO) { summary(profile) }
        show(ProfileQuickSheet(activity, info, ::close,
            update = { close(); send(ProfilesDesign.Request.Update(profile)) },
            details = { close(); send(ProfilesDesign.Request.Edit(profile)) },
            all = { close(); all() }))
    }

    fun switchProfile(all: () -> Unit, send: (ProfilesDesign.Request) -> Unit) = open(all) {
        val profiles = withProfile { queryAll() }.filter { it.imported }.inDisplayOrder(store.profileOrder)
        if (profiles.size < 2) {
            all()
            return@open
        }
        val choices = profiles.map {
            DashboardProfileChoice(it.uuid, it.name, it.type.toString(activity), it.active)
        }
        show(ProfileSwitcherSheet(activity, choices, ::close) { id ->
            val target = profiles.firstOrNull { it.uuid == id && !it.active }
            close()
            if (target != null) send(ProfilesDesign.Request.Active(target))
        })
    }

    private fun summary(profile: Profile): QuickProfile {
        val counts = if (profile.imported) readProfileCounts(
            activity.filesDir.resolve("imported").resolve(profile.uuid.toString()).resolve("config.yaml")
        ) else null
        val total = profile.total.takeIf { it > 1 }
        val used = if (profile.upload >= 0 && profile.download >= 0 &&
            profile.upload <= Long.MAX_VALUE - profile.download) profile.upload + profile.download else null
        val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
        fun date(epoch: Long) = if (epoch > 0) format.format(Date(epoch)) else null
        return QuickProfile(
            name = profile.name, type = profile.type.toString(activity), updated = date(profile.updatedAt),
            expiry = date(profile.expire),
            usage = if (used != null && total != null) used.toBytesString() + " / " + total.toBytesString() else null,
            progress = if (used != null && total != null) (used * 1000.0 / total).toInt().coerceIn(0, 1000) else null,
            canUpdate = profile.imported && profile.type != Profile.Type.File,
            groups = counts?.groups, proxies = counts?.proxies, rules = counts?.rules, providers = counts?.providers,
        )
    }

    fun groups(all: () -> Unit) = open(all) {
        selection?.join()
        val offline = !running()
        val cached = if (offline) loadOffline().associateBy { it.name } else emptyMap()
        val names = if (offline) cached.keys.toList()
            else withClash { queryProxyGroupNames(store.proxyExcludeNotSelectable) }
        if (running() == offline) return@open
        if (names.isEmpty()) {
            all()
            return@open
        }
        val initial = store.proxyLastGroup.takeIf { it in names } ?: names.first()
        lateinit var view: GroupQuickSheet
        var current: QuickGroup? = null
        view = GroupQuickSheet(activity, names, initial, offline, ::close, { close(); all() }) { name, action ->
            val owner = dialog
            if (owner == null || running() == offline) {
                close()
            } else if (offline) {
                val group = cached[name]
                view.complete(name, group?.let { QuickGroup(it.name, "", false, it.members) })
            } else {
                val job = scope.launch {
                    try {
                        val success = actions.apply(name, current, action)
                        if (dialog !== owner || !running()) return@launch
                        val result = withClash { queryProxyGroup(name, store.proxySort) }
                        if (dialog !== owner || !running()) return@launch
                        current = QuickGroup(name, result.now, result.type == "Selector", result.proxies)
                        view.complete(name, current, !success)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (dialog === owner) view.complete(name, null)
                    }
                }
                // An accepted selector change must still invalidate the exit IP if the user
                // dismisses the sheet during the binder call. Other pending reads can be dropped.
                if (action is GroupAction.Select) selection = job else loading = job
            }
        }
        show(view)
        view.start()
    }
}

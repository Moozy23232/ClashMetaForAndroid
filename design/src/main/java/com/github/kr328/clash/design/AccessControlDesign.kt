package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import com.github.kr328.clash.design.component.AccessControlMenu
import com.github.kr328.clash.design.databinding.DesignAccessControlBinding
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyDashHeaderScrim
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.design.view.AccessList
import com.github.kr328.clash.service.model.AccessControlMode

class AccessControlDesign(
    context: Context,
    uiStore: UiStore,
    selected: MutableSet<String>,
    mode: AccessControlMode,
) : Design<AccessControlDesign.Request>(context) {
    enum class Request {
        ReloadApps, SelectAll, SelectNone, SelectInvert, Import, Export,
    }

    private val binding = DesignAccessControlBinding.inflate(context.layoutInflater, context.root, false)
    override val root: View get() = binding.root

    private val list = AccessList(root, this, selected, mode)
    private val menu by lazy { AccessControlMenu(context, binding.menuView, uiStore, requests) }
    val apps: List<AppInfo> get() = list.apps

    fun patchApps(apps: List<AppInfo>) = list.submit(apps)
    fun rebindAll() = list.refreshSelection()
    fun dismissSearch(): Boolean = list.dismiss()

    init {
        binding.self = this
        binding.activityBarLayout.applyDashHeaderScrim()
        binding.menuView.setOnClickListener { menu.show() }
        binding.activityBarCloseView.setOnClickListener {
            if (!dismissSearch()) (context as? android.app.Activity)?.onBackPressed()
        }
    }
}

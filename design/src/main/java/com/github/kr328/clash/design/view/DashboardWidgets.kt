package com.github.kr328.clash.design.view

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import com.github.kr328.clash.design.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Maps the saved layout to the original live views without changing the data-binding callbacks. */
internal class DashboardWidgets(
    root: View,
    status: DashboardStatus,
    saved: String,
    onSave: (String) -> Unit,
    onNetwork: () -> Unit,
    onRefresh: () -> Unit,
) {
    private val context = root.context
    private val metrics = DashboardWidget.entries.filterNot { it in DashboardLayout.defaults }
        .associateWith { DashboardMetric(context, it) }
    private var layout = DashboardLayout.decode(saved)
    val exitVisible get() = layout.showExit
    val durationVisible get() = layout.showDuration
    private val board: DashboardBoard

    init {
        val list = checkNotNull(root.findViewById<DashboardList>(R.id.dashboard_list))
        val source = checkNotNull(root.findViewById<ViewGroup>(R.id.dashboard_sources))
        fun card(id: Int) = checkNotNull(source.findViewById<View>(id))
        val cards = mapOf(
            DashboardWidget.Status to status.root,
            DashboardWidget.Speed to card(R.id.speed_card),
            DashboardWidget.Outbound to card(R.id.mode_card),
            DashboardWidget.Profile to card(R.id.profile_card),
            DashboardWidget.Groups to card(R.id.groups_card),
        ) + metrics
        val tiles = card(R.id.speed_tiles) as LinearLayout
        val summary = card(R.id.speed_summary)
        val header = checkNotNull(root.findViewById<View>(R.id.dash_header))
        list.header = header
        list.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = right - left - list.paddingLeft - list.paddingRight
            val stack = width < context.dp(278) * context.resources.configuration.fontScale
            val orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (tiles.orientation != orientation) {
                tiles.orientation = orientation
                for (i in 0..1) {
                    val tile = tiles.getChildAt(i)
                    val params = tile.layoutParams as LinearLayout.LayoutParams
                    params.width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0
                    params.weight = if (stack) 0f else 1f
                    params.marginStart = if (!stack && i == 1) context.dp(4) else 0
                    params.marginEnd = if (!stack && i == 0) context.dp(4) else 0
                    params.topMargin = if (stack && i == 1) context.dp(8) else 0
                    tile.layoutParams = params
                }
            }
            summary.visibility = if (stack) View.GONE else View.VISIBLE
        }
        source.removeAllViews()
        (source.parent as ViewGroup).removeView(source)
        for (key in listOf(DashboardWidget.Vpn, DashboardWidget.LocalIp, DashboardWidget.Memory)) {
            metrics.getValue(key).apply {
                isFocusable = true
                setOnClickListener { if (key == DashboardWidget.Vpn) onNetwork() else onRefresh() }
            }
        }
        board = DashboardBoard(list, root, layout, cards,
            preview = { status.setVisibility(it.showExit, it.showDuration) },
            save = { layout = it; onSave(it.encode()) },
            settings = ::statusSettings)
    }

    fun cancel() = board.cancel()
    fun contains(widget: DashboardWidget) = widget in layout.cards

    fun set(widget: DashboardWidget, value: String?, hint: String?) {
        if (contains(widget)) metrics.getValue(widget).set(value, hint)
    }

    private fun statusSettings(current: DashboardLayout, onApply: (DashboardLayout) -> Unit) {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(24)
            setPadding(pad, context.dp(12), pad, 0)
        }
        fun toggle(label: Int, checked: Boolean) = Switch(context).apply {
            setText(label)
            isChecked = checked
            minimumHeight = context.dp(52)
            switchPadding = context.dp(12)
            content.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val exit = toggle(R.string.widget_exit, current.showExit)
        val duration = toggle(R.string.widget_duration, current.showDuration)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.widget_settings)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                onApply(current.copy(showExit = exit.isChecked, showDuration = duration.isChecked))
            }
            .show()
    }
}

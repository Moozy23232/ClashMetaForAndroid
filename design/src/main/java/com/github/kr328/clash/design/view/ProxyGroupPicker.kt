package com.github.kr328.clash.design.view

import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.tabs.TabLayout

/** The owner still handles loading, page motion and group memory. */
internal class ProxyGroupPicker private constructor(
    private val anchor: View,
    private val names: List<String>,
    private val footer: View?,
    private val selected: () -> Int?,
    private val choose: (Int, String) -> Unit,
) : View.OnAttachStateChangeListener {
    constructor(anchor: View, tabs: TabLayout, names: List<String>) : this(
        anchor, names, null, { tabs.selectedTabPosition.takeIf { tabs.tabCount == names.size } },
        { position, name ->
            val tab = tabs.getTabAt(position)
            if (tabs.isShown && names.size == tabs.tabCount && tab?.text?.toString() == name) tab.select()
        },
    )

    constructor(anchor: View, footer: View, names: List<String>, current: () -> String, select: (String) -> Unit) : this(
        anchor, names, footer, { names.indexOf(current()).takeIf { it >= 0 } }, { _, name -> select(name) },
    )

    private val context get() = anchor.context
    private val Int.dp get() = context.dp(this)
    private var openList: RecyclerView? = null
    private var close: (() -> Unit)? = null

    init {
        anchor.setOnClickListener { show() }
    }

    private fun show() {
        if (openList != null || !anchor.isAttachedToWindow || !anchor.isShown ||
            !anchor.isEnabled || names.isEmpty()) return
        val centered = footer != null
        val index = selected() ?: return

        val visible = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        val xy = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val gap = 6.dp
        val margin = 12.dp
        // Align the sheet popup with its content to avoid slivers of the grid at both sides.
        val preferred = if (centered) (anchor.parent as? View)?.width ?: 304.dp else 304.dp
        val width = minOf(preferred, visible.width() - 2 * margin)
        val below = visible.bottom - xy[1] - anchor.height - gap - margin
        val above = xy[1] - visible.top - gap - margin
        val placeAbove = centered && below < 156.dp && above > below
        val available = minOf(visible.height() / 2, if (placeAbove) above else below)
        if (!centered && (width <= 0 || available <= 0)) return

        val background = checkNotNull(context.getDrawable(R.drawable.bg_dash_popup))
        val insets = Rect().also { background.getPadding(it) }
        val extra = insets.top + insets.bottom
        val list = RecyclerView(context)
        val rows = Rows(names.toList(), index) { position, name ->
            // A replaced proxy page may still have a queued click on an old holder.
            if (openList !== list) return@Rows
            dismiss()
            if (anchor.isShown && anchor.isEnabled && names.getOrNull(position) == name) {
                choose(position, name)
            }
        }
        list.apply {
            // The sheet keeps its close button on the physical right in both directions.
            layoutDirection = if (centered) anchor.rootView.layoutDirection else anchor.layoutDirection
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            adapter = rows
            isVerticalScrollBarEnabled = true
            contentDescription = anchor.contentDescription
            if (centered) {
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(8.dp)
            }
        }

        if (centered && (width < 96.dp || available < 48.dp + extra)) {
            showCompactSheet(rows, list)
            return
        }

        // Measure only a bounded viewport, even for hundreds of groups. Short menus hug
        // their contents. The first actual row accounts for system font scaling.
        val w = View.MeasureSpec.makeMeasureSpec(
            (width - insets.left - insets.right).coerceAtLeast(0), View.MeasureSpec.EXACTLY
        )
        val manager = list.layoutManager as LinearLayoutManager
        // If the measured list consumes the entire popup height, RecyclerView may reuse
        // this layout on attach. Include the selected group in that first pass as well.
        manager.scrollToPosition(rows.checked)
        list.measure(w, View.MeasureSpec.makeMeasureSpec(
            (available - extra).coerceAtLeast(0), View.MeasureSpec.AT_MOST
        ))
        val rowHeight = list.getChildAt(0)?.measuredHeight ?: return
        var height = minOf(list.measuredHeight, rowHeight * 7)
        if (height <= 0) return
        var offset = (height - rowHeight).coerceAtLeast(0) / 2
        if (footer != null) {
            // Fit whole rows between the capsule and the search field. Centering in
            // pixels on an even number of rows would cut text at both ends.
            val end = IntArray(2).also { footer.getLocationOnScreen(it) }
            val room = end[1] - 4.dp - xy[1] - anchor.height - gap - extra
            if (!placeAbove && room >= rowHeight * 2) height = minOf(height, room)
            if (height < rowHeight) return showCompactSheet(rows, list)
            val spare = height % rowHeight
            list.setPadding(0, spare / 2, 0, spare - spare / 2)
            offset = ((height / rowHeight - 1) / 2) * rowHeight
        }
        manager.scrollToPositionWithOffset(rows.checked, offset)
        val aligned = if (centered) {
            xy[0] + (anchor.width - width) / 2
        } else if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            xy[0]
        } else {
            xy[0] + anchor.width - width
        }
        val left = aligned.coerceIn(visible.left + margin, visible.right - margin - width)
        val window = PopupWindow(context).apply {
            contentView = list
            setBackgroundDrawable(background)
            this.width = width
            this.height = height + extra
            isFocusable = true
            isOutsideTouchable = true
            elevation = 8.dp.toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener { released(list) }
        }
        opened(list, window::dismiss)
        val dy = if (placeAbove) -anchor.height - gap - window.height else gap
        window.showAsDropDown(anchor, left - xy[0], dy, Gravity.LEFT)
    }

    // A split-screen window with the keyboard open can have less than one row
    // on either side of the capsule. Reuse the same rows in a resizable sheet.
    private fun showCompactSheet(rows: Rows, list: RecyclerView) {
        val dialog = AppBottomSheetDialog(context, startExpanded = false)
        val content = DashboardSheet(context, context.getString(R.string.sheet_group), dialog::dismiss)
        content.addView(list, LinearLayout.LayoutParams(-1, -2, 1f))
        dialog.setDashboardContent(content)
        dialog.setOnDismissListener { released(list) }
        opened(list, dialog::dismiss)
        list.scrollToPosition(rows.checked)
        dialog.show()
    }

    private fun opened(list: RecyclerView, dismiss: () -> Unit) {
        openList = list
        close = dismiss
        anchor.addOnAttachStateChangeListener(this)
    }

    private fun released(list: RecyclerView) {
        if (openList !== list) return
        openList = null
        close = null
        anchor.removeOnAttachStateChangeListener(this)
    }

    fun selectionChanged(index: Int) {
        val list = openList ?: return
        val rows = list.adapter as Rows
        if (index !in 0 until rows.itemCount || rows.checked == index) return
        val previous = rows.checked
        rows.checked = index
        if (previous >= 0) rows.notifyItemChanged(previous)
        rows.notifyItemChanged(index)
        list.scrollToPosition(index)
    }

    fun dismiss(): Boolean {
        val current = openList ?: return false
        close?.invoke()
        released(current)
        return true
    }

    override fun onViewDetachedFromWindow(v: View) { dismiss() }
    override fun onViewAttachedToWindow(v: View) = Unit

    private class Holder(val label: TextView) : RecyclerView.ViewHolder(label)

    private inner class Rows(
        private val groups: List<String>,
        var checked: Int,
        private val choose: (Int, String) -> Unit,
    ) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val label = TextView(context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                textSize = 16f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.MIDDLE
                minimumHeight = 48.dp
                setPaddingRelative(16.dp, 10.dp, 14.dp, 10.dp)
                compoundDrawablePadding = 10.dp
                isFocusable = true
                setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
                setBackgroundResource(R.drawable.bg_dash_ripple_rounded)
            }
            return Holder(label).also { holder ->
                label.setOnClickListener {
                    val position = holder.bindingAdapterPosition
                    if (position in groups.indices) choose(position, groups[position])
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.label) {
            text = groups[position]
            isSelected = position == checked
            if (footer != null) setTextColor(context.resolveThemedColor(
                if (isSelected) R.attr.dashAccentInk else R.attr.dashTextPrimary
            ))
            val check = if (isSelected) context.getDrawable(R.drawable.ic_dash_check)?.mutate()?.apply {
                setTint(context.resolveThemedColor(R.attr.dashAccent))
            } else null
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, check, null)
        }
    }
}

package com.github.kr328.clash.design.view

import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.tabs.TabLayout

/** Navigation only. The same TabLayout owns loaded-page checks, motion and group memory. */
internal class ProxyGroupPicker(
    private val anchor: View,
    private val tabs: TabLayout,
    private val names: List<String>,
) : View.OnAttachStateChangeListener {
    private val context get() = anchor.context
    private val Int.dp get() = context.dp(this)
    private var popup: PopupWindow? = null

    init {
        anchor.setOnClickListener { show() }
    }

    private fun show() {
        if (popup != null || !anchor.isAttachedToWindow || !anchor.isShown ||
            names.isEmpty() || tabs.tabCount != names.size) return

        val visible = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        val xy = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val gap = 6.dp
        val margin = 12.dp
        val width = minOf(304.dp, visible.width() - 2 * margin)
        val below = visible.bottom - xy[1] - anchor.height - gap - margin
        val available = minOf(visible.height() / 2, below)
        if (width <= 0 || available <= 0) return

        val background = checkNotNull(context.getDrawable(R.drawable.bg_dash_popup))
        val insets = Rect().also { background.getPadding(it) }
        val extra = insets.top + insets.bottom
        val window = PopupWindow(context)
        val rows = Rows(names.toList(), tabs.selectedTabPosition) { position, name ->
            // A replaced proxy page may still have a queued click on an old holder.
            if (popup !== window) return@Rows
            dismiss()
            val tab = tabs.getTabAt(position)
            if (anchor.isShown && tabs.isShown && names.size == tabs.tabCount &&
                names.getOrNull(position) == name && tab?.text?.toString() == name) {
                tab.select()
            }
        }
        val list = RecyclerView(context).apply {
            layoutDirection = anchor.layoutDirection
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            adapter = rows
            isVerticalScrollBarEnabled = true
            contentDescription = anchor.contentDescription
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
        val height = minOf(list.measuredHeight, rowHeight * 7)
        if (height <= 0) return
        manager.scrollToPositionWithOffset(rows.checked, (height - rowHeight).coerceAtLeast(0) / 2)
        val aligned = if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            xy[0]
        } else {
            xy[0] + anchor.width - width
        }
        val left = aligned.coerceIn(visible.left + margin, visible.right - margin - width)
        window.apply {
            contentView = list
            setBackgroundDrawable(background)
            this.width = width
            this.height = height + extra
            isFocusable = true
            isOutsideTouchable = true
            elevation = 8.dp.toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener {
                if (popup === window) {
                    popup = null
                    anchor.removeOnAttachStateChangeListener(this@ProxyGroupPicker)
                }
            }
        }
        popup = window
        anchor.addOnAttachStateChangeListener(this)
        window.showAsDropDown(anchor, left - xy[0], gap, Gravity.LEFT)
    }

    fun selectionChanged(index: Int) {
        val list = popup?.contentView as? RecyclerView ?: return
        val rows = list.adapter as Rows
        if (index !in 0 until rows.itemCount || rows.checked == index) return
        val previous = rows.checked
        rows.checked = index
        if (previous >= 0) rows.notifyItemChanged(previous)
        rows.notifyItemChanged(index)
        list.scrollToPosition(index)
    }

    fun dismiss(): Boolean {
        val current = popup ?: return false
        current.dismiss()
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
            val check = if (isSelected) context.getDrawable(R.drawable.ic_dash_check)?.mutate()?.apply {
                setTint(context.resolveThemedColor(R.attr.dashAccent))
            } else null
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, check, null)
        }
    }
}

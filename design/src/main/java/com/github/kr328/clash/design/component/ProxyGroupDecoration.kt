package com.github.kr328.clash.design.component

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.adapter.GroupedProxyAdapter

/** A single continuous surface per visible group, including incomplete grid rows. */
internal class ProxyGroupDecoration(
    private val config: ProxyViewConfig,
    private val groups: GroupedProxyAdapter,
) : RecyclerView.ItemDecoration(), View.OnLayoutChangeListener {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = config.groupSurface }
    private val edge = config.layoutPadding
    private val inset = (edge * 2).toInt()
    private val radius = 23f * config.context.resources.displayMetrics.density

    override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
        if (oldRight > oldLeft && right - left != oldRight - oldLeft)
            (view as RecyclerView).invalidateItemDecorations()
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        outRect.setEmpty()
        val position = parent.getChildAdapterPosition(view)
        val group = groups.groupAt(position)
        if (group < 0 || groups.headerPosition(group) == position) return
        val grid = parent.layoutManager as? GridLayoutManager ?: return
        val columns = grid.spanCount / grid.spanSizeLookup.getSpanSize(position)
        val first = groups.headerPosition(group) + 1
        val index = position - first
        val column = index % columns
        val start = inset * (columns - column) / columns
        val end = inset * (column + 1) / columns
        val rtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        outRect.left = if (rtl) end else start
        outRect.right = if (rtl) start else end
        if (index / columns == (groups.headerPosition(group + 1) - first - 1) / columns)
            outRect.bottom = inset
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val left = parent.paddingLeft + edge
        val right = parent.width - parent.paddingRight - edge
        var active = -1
        var top = 0f
        var bottom = 0f
        var last = -1
        // GridLayoutManager lays out a group's visible rows consecutively. Extend open
        // ends past the viewport so clipped groups never acquire rounded seams.
        fun finish() {
            if (active < 0 || groups.headerPosition(active + 1) == groups.headerPosition(active) + 1) return
            val end = if (last + 1 == groups.headerPosition(active + 1)) bottom + edge else bottom + radius
            canvas.drawRoundRect(left, top, right, end, radius, radius, paint)
        }
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            val position = parent.getChildAdapterPosition(child)
            val group = groups.groupAt(position)
            if (group < 0) continue
            if (active != group) {
                finish()
                active = group
                top = if (position == groups.headerPosition(group)) child.top + edge else child.top - radius
            }
            bottom = child.bottom.toFloat()
            last = position
        }
        finish()
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.widget.LinearLayout
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor

/** The tools page and preference screens share the same inset list surface.
 * Draw between the currently visible rows, including when a provider is removed. */
class SettingsSection @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val rule = Paint().apply { color = context.resolveThemedColor(R.attr.dashCardStroke) }
    private val label = Rect()
    private val inset = resources.getDimensionPixelSize(R.dimen.section_inset)

    init {
        orientation = VERTICAL
        setBackgroundResource(R.drawable.bg_widget_card)
        clipToOutline = true
        elevation = resources.displayMetrics.density
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var first = true
        for (i in 0 until childCount) {
            val row = getChildAt(i)
            if (row.visibility != VISIBLE || row.height == 0) continue
            if (first) {
                first = false
                continue
            }
            val title = row.findViewById<android.view.View>(R.id.title_view)
            if (title != null) {
                title.getDrawingRect(label)
                offsetDescendantRectToMyCoords(title, label)
            } else label.set(inset, 0, width - inset, 0)
            val start = if (rtl) inset else label.left
            val end = if (rtl) label.right else width - inset
            val y = row.top.toFloat()
            canvas.drawRect(start.toFloat(), y, end.toFloat(), y + 1f, rule)
        }
    }
}

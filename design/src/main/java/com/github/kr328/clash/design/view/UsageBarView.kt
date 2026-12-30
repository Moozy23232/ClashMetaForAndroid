package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor

/** A continuous track. The fill's outer edge, including its cap, is the usage fraction. */
class UsageBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val stroke = 4f * resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val warning = context.resolveThemedColor(R.attr.dashDelayWarn)
    private val track = ColorUtils.blendARGB(
        context.resolveThemedColor(R.attr.dashCardInner),
        context.resolveThemedColor(R.attr.dashTextSecondary), 0.13f,
    )

    var usageProgress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, 1000)
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val span = width.toFloat()
        val radius = minOf(stroke, height.toFloat(), span) / 2f
        if (radius <= 0f) return
        val top = height / 2f - radius
        val bottom = top + radius * 2f
        if (usageProgress < 1000) {
            paint.color = track
            canvas.drawRoundRect(0f, top, span, bottom, radius, radius, paint)
        }
        if (usageProgress == 0) return
        paint.color = if (usageProgress >= 900) warning else accent
        val fill = span * usageProgress / 1000f
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val left = if (rtl) span - fill else 0f
        val right = left + fill
        if (fill < radius * 2f) {
            // Do not turn sub-cap values into a fixed minimum dot.
            val saved = canvas.save()
            canvas.clipRect(left, top, right, bottom)
            canvas.drawRoundRect(0f, top, span, bottom, radius, radius, paint)
            canvas.restoreToCount(saved)
        } else {
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlin.math.PI
import kotlin.math.sin

/** Determinate M3-style usage: a filled wave, remaining track and end dot. */
class WavyUsageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val stroke = 4f * density
    private val amplitude = 3f * density
    private val wavelength = 12f * density
    private val gap = 6f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
    }
    private val wave = Path()
    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val warning = context.resolveThemedColor(R.attr.dashDelayWarn)
    private val track = context.resolveThemedColor(R.attr.dashCardInner)

    // Keep the existing dashboard binding's 0..1000 representation.
    var usageProgress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, 1000)
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val start = stroke / 2
        val end = width - stroke / 2
        if (end <= start || height < stroke) return
        val mid = height / 2f
        val fraction = usageProgress / 1000f
        val split = start + (end - start) * fraction
        val active = if (usageProgress >= 900) warning else accent
        val amp = amplitude.coerceAtMost((height - stroke) / 2)

        val save = canvas.save()
        if (layoutDirection == LAYOUT_DIRECTION_RTL) {
            canvas.translate(width.toFloat(), 0f)
            canvas.scale(-1f, 1f)
        }
        paint.style = Paint.Style.STROKE
        if (usageProgress > 0) {
            wave.reset()
            wave.moveTo(start, mid)
            var x = start + density
            while (x < split) {
                wave.lineTo(x, waveY(x, start, mid, amp))
                x += density
            }
            wave.lineTo(split, waveY(split, start, mid, amp))
            paint.color = active
            canvas.drawPath(wave, paint)
        }

        if (usageProgress < 1000) {
            val remainingStart = if (usageProgress == 0) start else split + gap + stroke
            val remainingEnd = end - gap - stroke
            paint.color = track
            if (remainingEnd > remainingStart) {
                canvas.drawLine(remainingStart, mid, remainingEnd, mid, paint)
            }
            if (end - split > stroke || usageProgress == 0) {
                paint.style = Paint.Style.FILL
                paint.color = active
                canvas.drawCircle(end, mid, stroke / 2, paint)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun waveY(x: Float, start: Float, mid: Float, amp: Float): Float =
        mid + amp * sin((x - start) / wavelength * 2 * PI).toFloat()
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** Small fixed-history chart for the dashboard, driven only by actual traffic samples. */
class TrafficHistoryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val samples = LongArray(30)
    private var next = 0
    private var count = 0
    private var nonzero = 0
    private val line = Path()
    private val area = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var lineColor = Color.TRANSPARENT
    private var fillColor = Color.TRANSPARENT

    fun setSeriesColor(color: Int, secondary: Boolean) {
        lineColor = Color.argb(if (secondary) 0x55 else 0x95, Color.red(color), Color.green(color), Color.blue(color))
        fillColor = Color.argb(if (secondary) 0x0C else 0x1C, Color.red(color), Color.green(color), Color.blue(color))
        invalidate()
    }

    fun append(bytesPerSecond: Long) {
        val value = bytesPerSecond.coerceAtLeast(0)
        val wasNonzero = nonzero != 0
        // When the whole full history is unchanged, shifting it cannot
        // affect the visual result. Leave the existing display list intact.
        if (count == samples.size && samples.all { it == value }) return
        if (count == samples.size && samples[next] != 0L) nonzero--
        samples[next] = value
        if (value != 0L) nonzero++
        next = (next + 1) % samples.size
        count = (count + 1).coerceAtMost(samples.size)
        if (wasNonzero || nonzero != 0) invalidate()
    }

    fun clear() {
        if (nonzero != 0) invalidate()
        samples.fill(0)
        next = 0
        count = 0
        nonzero = 0
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (count < 2 || nonzero == 0 || width <= 0 || height <= 0) return
        val first = (next - count + samples.size) % samples.size
        var peak = 8L * 1024
        for (i in 0 until count) {
            peak = maxOf(peak, samples[(first + i) % samples.size])
        }
        val spacing = width.toFloat() / (samples.size - 1)
        val startX = width - spacing * (count - 1)
        val baseline = height.toFloat()
        val available = baseline - paint.strokeWidth
        line.reset()
        var lastX = startX
        var lastY = baseline - (samples[first].toDouble() / peak * available).toFloat()
        line.moveTo(lastX, lastY)
        for (i in 1 until count) {
            val x = startX + spacing * i
            val y = baseline - (samples[(first + i) % samples.size].toDouble() / peak * available).toFloat()
            // Flat tangents at sample boundaries give a soft curve without
            // overshooting any measured value (no artificial traffic peaks).
            val midX = (lastX + x) / 2
            line.cubicTo(midX, lastY, midX, y, x, y)
            lastX = x
            lastY = y
        }
        area.set(line)
        area.lineTo(lastX, baseline)
        area.lineTo(startX, baseline)
        area.close()
        paint.style = Paint.Style.FILL
        paint.color = fillColor
        canvas.drawPath(area, paint)
        paint.style = Paint.Style.STROKE
        paint.color = lineColor
        canvas.drawPath(line, paint)
    }
}

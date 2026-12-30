package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A static skeleton occupies the exact line box used by the result. */
class StatusField(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    private val skeleton = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.resolveThemedColor(R.attr.dashCardInner)
    }
    var loading = false
        set(value) {
            field = value
            invalidate()
        }

    private val preferred = textSize
    private val minimum = maxOf(14f * resources.displayMetrics.density,
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (id == R.id.exit_probe_title && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val available = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight - 2
            val value = text.toString()
            val fit = if (available > 0 && value.isNotEmpty() && value.all { it == '.' || it in '0'..'9' }) {
                val needed = paint.measureText(value).coerceAtLeast(1f)
                (textSize * available / needed).coerceIn(minOf(minimum, preferred), preferred)
            } else preferred
            if (kotlin.math.abs(fit - textSize) > 0.1f) setTextSize(TypedValue.COMPLEX_UNIT_PX, fit)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        if (!loading) return super.onDraw(canvas)
        val radius = height * 0.3f
        canvas.drawRoundRect(0f, height * 0.2f, width.toFloat(), height * 0.8f, radius, radius, skeleton)
    }
}

/** Native circular artwork, independent of regional-indicator fonts and emoji padding. */
class ExitFlag(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val ink = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val base = context.resolveThemedColor(R.attr.dashCardInner)
    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bounds = RectF()
    private var symbol: String? = null
    private var artwork: Bitmap? = null
    private var load: Job? = null
    private var checking = false
    private val progress = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 960L
        repeatCount = ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    fun setCountry(code: String?, loading: Boolean) {
        val iso = code?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
        load?.cancel()
        symbol = iso
        artwork = iso?.let(CountryFlag::cached)
        checking = loading
        if (isAttachedToWindow) loadFlag()
        syncProgress()
        invalidate()
    }

    private fun loadFlag() {
        val code = symbol ?: return
        if (checking || artwork != null) return
        load = CoroutineScope(Dispatchers.Main.immediate).launch {
            val tile = withContext(Dispatchers.IO) { CountryFlag.read(context, code) }
            if (code == symbol && isAttachedToWindow) {
                artwork = tile
                invalidate()
            }
        }
    }

    private fun syncProgress() {
        if (checking && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())) {
            if (!progress.isStarted) progress.start()
        } else progress.cancel()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loadFlag()
        syncProgress()
    }

    override fun onDetachedFromWindow() {
        load?.cancel()
        load = null
        progress.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (checking) syncProgress()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (checking) syncProgress()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        val mark = symbol
        paint.style = Paint.Style.FILL
        paint.color = base
        canvas.drawCircle(cx, cy, r * 0.86f, paint)
        paint.color = ink
        if (mark != null && !checking) {
            val bitmap = artwork
            if (bitmap != null) {
                val edge = r * 0.86f
                bounds.set(cx - edge, cy - edge, cx + edge, cy + edge)
                paint.isFilterBitmap = true
                canvas.drawBitmap(bitmap, null, bounds, paint)
            } else {
                paint.textSize = r * 0.67f
                canvas.drawText(mark, cx, cy - (paint.ascent() + paint.descent()) / 2f, paint)
            }
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.076f
            paint.strokeCap = Paint.Cap.ROUND
            if (checking) {
                paint.color = accent
                val edge = r * 0.954f
                bounds.set(cx - edge, cy - edge, cx + edge, cy + edge)
                canvas.drawArc(bounds, progress.animatedFraction * 360f - 90f, 104f, false, paint)
            } else {
                val edge = r * 0.42f
                canvas.drawCircle(cx, cy, edge, paint)
                canvas.drawOval(cx - edge * 0.44f, cy - edge, cx + edge * 0.44f, cy + edge, paint)
                canvas.drawLine(cx - edge, cy, cx + edge, cy, paint)
            }
        }
    }
}

/** The filled stopped disc opens into a nine-lobed ring on confirmed service start. */
class StatusPowerButton(context: Context, attrs: AttributeSet?) : ImageButton(context, attrs) {
    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val card = context.resolveThemedColor(R.attr.dashCard)
    private val ink = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val bounds = RectF()
    private var running = false
    private var fraction = 0f
    private val change = ValueAnimator().apply {
        addUpdateListener {
            fraction = it.animatedValue as Float
            invalidate()
        }
    }

    fun setRunning(value: Boolean) {
        if (running == value) return
        running = value
        change.cancel()
        val target = if (value) 1f else 0f
        if (!isShown || !isLaidOut || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            fraction = target
            invalidate()
        } else {
            change.setFloatValues(fraction, target)
            change.duration = if (value) 500L else 420L
            change.start()
        }
    }

    override fun onDetachedFromWindow() {
        change.cancel()
        fraction = if (running) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        paint.style = Paint.Style.FILL
        paint.color = (accent and 0x00FFFFFF) or 0x26000000
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = accent
        if (fraction <= 0f) {
            canvas.drawCircle(cx, cy, r * 0.935f, paint)
        } else {
            shape.rewind()
            for (step in 0 until 144) {
                val angle = 2 * PI * step / 144
                val radius = r * (0.935 + 0.055 * fraction * cos(9 * angle))
                val x = cx + (cos(angle) * radius).toFloat()
                val y = cy + (sin(angle) * radius).toFloat()
                if (step == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
            }
            shape.close()
            canvas.drawPath(shape, paint)
            paint.color = card
            canvas.drawCircle(cx, cy, r * 0.66f * fraction, paint)
        }
        if (isPressed) {
            paint.color = 0x28FFFFFF
            canvas.drawCircle(cx, cy, r, paint)
        }
        paint.style = Paint.Style.STROKE
        if (isFocused && !isInTouchMode) {
            paint.color = ink
            paint.strokeWidth = r * 0.036f
            canvas.drawCircle(cx, cy, r * 0.975f, paint)
        }
        paint.color = if (fraction >= 0.60f) accent else Color.WHITE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = r * 0.085f
        val half = r * 0.248f
        bounds.set(cx - half, cy - half * 0.93f, cx + half, cy + half * 1.07f)
        canvas.drawArc(bounds, -50f, 280f, false, paint)
        canvas.drawLine(cx, cy - half * 1.13f, cx, cy - half * 0.02f, paint)
    }
}

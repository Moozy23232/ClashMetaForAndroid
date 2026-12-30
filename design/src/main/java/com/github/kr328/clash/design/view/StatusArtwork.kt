package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.Settings
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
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

/** One finite timeline for the six-lobed card glow and nine-lobed power ring. */
class StatusPowerButton(context: Context, attrs: AttributeSet?) : ImageButton(context, attrs) {
    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val card = context.resolveThemedColor(R.attr.dashCard)
    private val ink = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val bounds = RectF()
    private val glowCurve = PathInterpolator(0.2f, 0.9f, 0.3f, 1f)
    private val buttonCurve = PathInterpolator(0.3f, 1.25f, 0.5f, 1f)
    private val strength = if (ColorUtils.calculateLuminance(card) < 0.5) 1.4f else 1f
    private fun tint(alpha: Float) = ColorUtils.setAlphaComponent(accent, (alpha * strength * 255).toInt())
    private val glow = RadialGradient(0f, 0f, 1f, tint(0.16f), tint(0.03f), Shader.TileMode.CLAMP)
    private val shade = RadialGradient(0f, 0f, 1f, intArrayOf(0x29000000, 0x21000000, 0),
        floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP)
    private var dashboard: DashboardList? = null
    private var running = false
    private var phase = 0f
    private var buttonPhase = 0f
    private var startGlow = 0f
    private var startButton = 0f
    private val change = ValueAnimator().apply {
        interpolator = LinearInterpolator()
        addUpdateListener {
            val elapsed = it.animatedValue as Float
            phase = if (running) (startGlow + elapsed / 700f).coerceAtMost(1f)
                else (startGlow - elapsed / 420f).coerceAtLeast(0f)
            buttonPhase = if (running) (startButton + elapsed / 540f).coerceAtMost(1f)
                else (startButton - elapsed / 420f).coerceAtLeast(0f)
            repaint()
        }
    }

    private fun repaint() {
        invalidate()
        (parent as? StatusCardLayout)?.invalidate()
    }

    internal val transitioning get() = change.isStarted

    internal fun settle() {
        change.cancel()
        phase = if (running) 1f else 0f
        buttonPhase = phase
        repaint()
    }

    fun setRunning(value: Boolean) {
        if (running == value) return
        running = value
        if (!isShown || !isLaidOut || windowVisibility != VISIBLE || dashboard?.pageSelected == false ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) ||
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        ) return settle()
        change.cancel()
        startGlow = phase
        startButton = buttonPhase
        val span = if (value) maxOf((1f - phase) * 700f, (1f - buttonPhase) * 540f)
            else maxOf(phase, buttonPhase) * 420f
        change.duration = kotlin.math.ceil(span).toLong()
        change.setFloatValues(0f, change.duration.toFloat())
        change.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        var ancestor = parent
        while (ancestor != null && ancestor !is DashboardList) ancestor = ancestor.parent
        dashboard = ancestor as? DashboardList
    }

    override fun onDetachedFromWindow() {
        settle()
        dashboard = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && isAttachedToWindow) settle()
    }

    // A contour is sampled once, then morphed in local coordinates. No bitmap,
    // software blur, per-frame path allocation or background clock.
    private fun contour(lobes: Int, amount: Float, depth: Float) {
        shape.rewind()
        for (i in 0 until STEPS) {
            val r = 1f - depth * amount * (1f - cosine[(lobes * i) % STEPS])
            val x = cosine[i] * r
            val y = sine[i] * r
            if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        shape.close()
    }

    internal fun drawBackdrop(canvas: Canvas, cardHeight: Int) {
        if (visibility != VISIBLE || width <= 0) return
        val open = glowCurve.getInterpolation(phase)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val radius = width * 0.46f + context.dp(8)
        val extent = radius + (cardHeight * 0.7f - radius) * open
        val save = canvas.save()
        canvas.translate(left + width / 2f, top + height / 2f)
        if (rtl) canvas.scale(-1f, 1f)
        canvas.translate(-0.064f * cardHeight * open, 0f)
        canvas.rotate(-88f + 60f * open)
        canvas.scale(extent, extent)
        contour(6, open, 0.063f)
        paint.style = Paint.Style.FILL
        paint.shader = glow
        paint.alpha = 255
        canvas.drawPath(shape, paint)
        paint.shader = null
        canvas.restoreToCount(save)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        val ring = buttonCurve.getInterpolation((buttonPhase * 540f / 500f).coerceIn(0f, 1f))
        val disc = buttonCurve.getInterpolation(((buttonPhase * 540f - 40f) / 500f).coerceIn(0f, 1f))
        val outer = r * (0.92f + 0.18f * ring)
        val save = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(40f * ring)
        canvas.scale(outer, outer)
        contour(9, ring, 0.041f)
        paint.style = Paint.Style.FILL
        paint.color = if (isPressed) ColorUtils.blendARGB(accent, Color.WHITE, 0.14f) else accent
        canvas.drawPath(shape, paint)
        canvas.restoreToCount(save)
        if (disc > 0f) {
            val radius = r * 0.66f * disc
            val shadow = canvas.save()
            canvas.translate(cx, cy + context.dp(2) * disc)
            canvas.scale(radius * 1.2f, radius * 1.2f)
            paint.shader = shade
            canvas.drawCircle(0f, 0f, 1f, paint)
            paint.shader = null
            canvas.restoreToCount(shadow)
            paint.color = card
            canvas.drawCircle(cx, cy, radius, paint)
        }
        paint.style = Paint.Style.STROKE
        if (isFocused && !isInTouchMode) {
            paint.color = ink
            paint.strokeWidth = r * 0.036f
            canvas.drawCircle(cx, cy, outer + r * 0.04f, paint)
        }
        paint.color = ColorUtils.blendARGB(Color.WHITE, accent, (disc / 0.6f).coerceIn(0f, 1f))
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = r * 0.085f
        val half = r * 0.248f
        bounds.set(cx - half, cy - half * 0.93f, cx + half, cy + half * 1.07f)
        canvas.drawArc(bounds, -50f, 280f, false, paint)
        canvas.drawLine(cx, cy - half * 1.13f, cx, cy - half * 0.02f, paint)
    }

    private companion object {
        const val STEPS = 180
        val cosine = FloatArray(STEPS) { cos(it * 2.0 * PI / STEPS).toFloat() }
        val sine = FloatArray(STEPS) { sin(it * 2.0 * PI / STEPS).toFloat() }
    }
}

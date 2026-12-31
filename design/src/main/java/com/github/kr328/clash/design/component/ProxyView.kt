package com.github.kr328.clash.design.component

import android.animation.AnimatorInflater
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.github.kr328.clash.design.R
import com.github.kr328.clash.common.compat.getDrawableCompat

class ProxyView(
    context: Context,
    config: ProxyViewConfig,
) : View(context) {

    companion object {
        private val MEDIUM_TYPEFACE: Typeface by lazy {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }

    init {
        // Rounded ripple matching the card, never a square press block.
        background = context.getDrawableCompat(R.drawable.bg_dash_ripple_rounded)
        stateListAnimator =
            AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                val cfg = state?.config ?: return
                val pad = cfg.layoutPadding.toInt()
                if (view.width > pad * 2 && view.height > pad * 2) {
                    outline.setRoundRect(pad, pad, view.width - pad, view.height - pad, cfg.cardRadius)
                }
            }
        }
        clipToOutline = true
    }

    private var lastOutlinePad = Float.NaN
    private var lastOutlineRadius = Float.NaN

    var state: ProxyViewState? = null
        set(value) {
            field = value
            if (value != null) {
                val pad = value.config.layoutPadding
                val radius = value.config.cardRadius
                if (pad != lastOutlinePad || radius != lastOutlineRadius) {
                    lastOutlinePad = pad
                    lastOutlineRadius = radius
                    invalidateOutline()
                }
                // With large fonts two column preferences may still produce the same cell
                // width. RecyclerView can then reuse the old measure specs after a rebind.
                if (measuredHeight > 0 && measuredHeight != value.config.rowHeight)
                    requestLayout()
            }
        }

    /** Tapping the latency area is independent of node selection. */
    var onDelayClick: (() -> Unit)? = null

    // Draw objects belong to recycled holders, not to every proxy model.
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val textMetrics = Paint.FontMetrics()
    private val cardRect = RectF()
    private val cardPath = Path()
    private val checkPath = Path()
    private val bolt = Path()
    private val medium get() = MEDIUM_TYPEFACE
    private val latencyRect = RectF()
    private val delayHitRect = RectF()
    private var latencyVisible = false
    private var testingTouch = false
    private val titleLabel = Label()
    private val subtitleLabel = Label()
    private val delayLabel = Label()
    private var measuredDelay: String? = null
    private var measuredSize = 0f
    private var measuredWidthPx = 0f

    // One entry per line of a recycled holder. The text can change without rebinding
    // (a linked selector changed or a test started), as can the badge and latency slots.
    // Each line uses a fixed typeface, independent of the animated foreground colour.
    private class Label {
        private var source: String? = null
        private var size = 0f
        private var width = 0f
        private var fitted = ""

        fun fit(value: String, paint: TextPaint, available: Float): String {
            if (value != source || paint.textSize != size || width != available) {
                source = value
                size = paint.textSize
                width = available
                fitted = TextUtils.ellipsize(
                    value, paint, available, TextUtils.TruncateAt.END, false, null
                ).toString()
            }
            return fitted
        }
    }

    constructor(context: Context) : this(context, ProxyViewConfig(context, 2))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val state = state ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val config = state.config

        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED ->
                resources.displayMetrics.widthPixels
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY ->
                MeasureSpec.getSize(widthMeasureSpec)
            else ->
                throw IllegalArgumentException("invalid measure spec")
        }

        val exceptHeight = config.rowHeight
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED ->
                exceptHeight
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY ->
                exceptHeight.coerceAtMost(MeasureSpec.getSize(heightMeasureSpec))
            else ->
                throw IllegalArgumentException("invalid measure spec")
        }

        setMeasuredDimension(width, height)
    }

    // A row can still have its full intrinsic height while hidden behind the
    // group header. Its visual and input clips must agree during that overlap.
    internal var hiddenTop = 0
        set(value) {
            if (field == value) return
            field = value
            importantForAccessibility = if (value > 0) IMPORTANT_FOR_ACCESSIBILITY_NO
                else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            invalidate()
        }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val model = state ?: return
        info.isSelected = model.selected
        if (contentDescription.isNullOrEmpty())
            info.contentDescription = listOf(model.title, model.subtitle, model.delayDescription).joinToString(", ")
        if (onDelayClick != null)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.url_test_view,
                context.getString(R.string.delay_test)))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == R.id.url_test_view) {
            val test = onDelayClick ?: return false
            test()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        testingTouch = false
        isPressed = false
        jumpDrawablesToCurrentState()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < hiddenTop) return false
        // Generous hit area around the latency label so it is easy to tap.
        val hit = delayHitRect.apply {
            set(latencyRect)
            inset(-maxOf(10f * density, (48f * density - width()) / 2), -13f * density)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                testingTouch = latencyVisible &&
                        onDelayClick != null &&
                        hit.contains(event.x, event.y)
                if (testingTouch) {
                    // Consume so the card itself is not selected/pressed.
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (testingTouch) {
                    testingTouch = false
                    if (hit.contains(event.x, event.y)) {
                        onDelayClick?.invoke()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                testingTouch = false
            }
        }

        return super.onTouchEvent(event)
    }

    override fun draw(canvas: Canvas) {
        if (hiddenTop > 0 && hiddenTop >= height) return
        val state = state ?: return super.draw(canvas)

        if (state.update(false))
            postInvalidateOnAnimation()

        val width = width.toFloat()
        val height = height.toFloat()

        val paint = shapePaint

        paint.reset()
        paint.isAntiAlias = true

        paint.color = state.background
        paint.style = Paint.Style.FILL

        val save = canvas.save()
        if (hiddenTop > 0) canvas.clipRect(0, hiddenTop, width.toInt(), height.toInt())
        val pad = state.config.layoutPadding
        val radius = state.config.cardRadius
        cardRect.set(pad, pad, width - pad, height - pad)
        canvas.drawRoundRect(cardRect, radius, radius, paint)
        if (!canvas.isHardwareAccelerated || hiddenTop > 0) {
            cardPath.rewind()
            cardPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW)
            canvas.clipPath(cardPath)
        }
        super.draw(canvas)
        canvas.restoreToCount(save)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val state = state ?: return
        val config = state.config
        val paint = shapePaint
        val density = resources.displayMetrics.density

        val width = width.toFloat()
        val height = height.toFloat()
        val pad = config.layoutPadding
        val content = config.contentPadding
        val left = pad + content
        val right = width - pad - content
        val verticalPadding = (if (config.proxyLine == 1) 6f else 10f) * density
        val top = pad + verticalPadding
        val bottom = height - pad - verticalPadding

        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val unknown = state.untested
        textPaint.textSize = config.delayTextSize
        textPaint.typeface = medium
        val delayText = state.delayText
        val warning = state.failed && !state.testing
        if (!unknown && !warning && (measuredDelay != delayText || measuredSize != textPaint.textSize)) {
            measuredDelay = delayText
            measuredSize = textPaint.textSize
            measuredWidthPx = textPaint.measureText(delayText)
        }
        val delayWidth = if (unknown || warning) 18f * density else measuredWidthPx
        val latencyHeight = maxOf(22f * density, textPaint.descent() - textPaint.ascent())
        val latencyWidth = delayWidth.coerceAtMost((right - left).coerceAtLeast(0f))
        val latencyLeft = if (rtl) left else right - latencyWidth
        latencyRect.set(latencyLeft, bottom - latencyHeight, latencyLeft + latencyWidth, bottom)
        latencyVisible = true

        val badgeSize = if (state.selected) 18f * density else 0f
        val titleMaxWidth = (right - left -
                if (state.selected) badgeSize + 8f * density else 0f)
            .coerceAtLeast(0f)
        val gap = maxOf(6f * density, config.subtitleTextSize * 0.5f)
        val subtitleMaxWidth = (right - left - latencyWidth - gap).coerceAtLeast(0f)

        // Title: single line, ellipsized, never under the check badge.
        textPaint.textSize = config.textSize
        textPaint.typeface = Typeface.DEFAULT
        val title = titleLabel.fit(state.title, textPaint, titleMaxWidth)
        textPaint.getFontMetrics(textMetrics)
        val titleHeight = textMetrics.descent - textMetrics.ascent
        val titleBaseline = top - textMetrics.ascent
        textPaint.color = state.controls
        textPaint.textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        val start = if (rtl) right else left
        canvas.drawText(title, start, titleBaseline, textPaint)

        // Second row: subtitle and latency share one centre line.
        val rowCenterY = latencyRect.centerY()
        textPaint.textSize = config.subtitleTextSize
        textPaint.typeface = Typeface.DEFAULT
        val subtitle = subtitleLabel.fit(state.subtitle, textPaint, subtitleMaxWidth)
        textPaint.getFontMetrics(textMetrics)
        val subtitleBaseline =
            rowCenterY - (textMetrics.ascent + textMetrics.descent) / 2
        val tinted = state.selected || state.background != config.unselectedBackground
        textPaint.color = if (tinted) state.controls else config.unselectedSubtitle
        canvas.drawText(subtitle, start, subtitleBaseline, textPaint)

        // Selected check badge, top-end, centred on the title row.
        if (state.selected) {
            val cx = if (rtl) left + badgeSize / 2 else right - badgeSize / 2
            val cy = top + titleHeight / 2
            paint.reset()
            paint.isAntiAlias = true
            paint.color = Color.argb(0x33, 0xFF, 0xFF, 0xFF)
            canvas.drawCircle(cx, cy, badgeSize / 2, paint)
            paint.color = state.controls
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            val check = checkPath.apply {
                reset()
                moveTo(cx - badgeSize * 0.22f, cy)
                lineTo(cx - badgeSize * 0.06f, cy + badgeSize * 0.16f)
                lineTo(cx + badgeSize * 0.24f, cy - badgeSize * 0.18f)
            }
            canvas.drawPath(check, paint)
            paint.style = Paint.Style.FILL
        }

        val delayColor = when {
            tinted -> state.controls
            state.testing || unknown -> config.unselectedSubtitle
            state.failed -> config.delayBad
            state.delay < 600 -> config.delayGood
            else -> config.delayWarn
        }
        if (unknown) {
            val cx = latencyRect.centerX()
            bolt.rewind()
            bolt.moveTo(cx + 3 * density, rowCenterY - 8 * density)
            bolt.lineTo(cx - 6 * density, rowCenterY + density)
            bolt.lineTo(cx - density, rowCenterY + density)
            bolt.lineTo(cx - 3 * density, rowCenterY + 8 * density)
            bolt.lineTo(cx + 6 * density, rowCenterY - density)
            bolt.lineTo(cx + density, rowCenterY - density)
            bolt.close()
            paint.color = delayColor
            canvas.drawPath(bolt, paint)
        } else if (warning) {
            val cx = latencyRect.centerX()
            paint.reset()
            paint.isAntiAlias = true
            paint.color = delayColor
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.65f * density
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawCircle(cx, rowCenterY, 7.5f * density, paint)
            canvas.drawLine(cx, rowCenterY - 3.7f * density, cx, rowCenterY + density, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, rowCenterY + 3.8f * density, density, paint)
        } else {
            textPaint.textSize = config.delayTextSize
            textPaint.typeface = medium
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = delayColor
            textPaint.getFontMetrics(textMetrics)
            val label = if (delayWidth <= latencyWidth) delayText
                else delayLabel.fit(delayText, textPaint, latencyWidth)
            canvas.drawText(label, latencyRect.centerX(),
                rowCenterY - (textMetrics.ascent + textMetrics.descent) / 2, textPaint)
        }
    }
}

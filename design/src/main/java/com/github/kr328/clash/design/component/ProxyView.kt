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

    init {
        // Rounded ripple matching the card, never a square press block.
        background = context.getDrawableCompat(R.drawable.bg_dash_ripple_rounded)
        stateListAnimator =
            AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
    }

    var state: ProxyViewState? = null

    /** Tapping the latency area is independent of node selection. */
    var onDelayClick: (() -> Unit)? = null

    // Draw objects belong to recycled holders, not to every proxy model.
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val textMetrics = Paint.FontMetrics()
    private val cardPath = Path()
    private val checkPath = Path()
    private val bolt = Path()
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val latencyRect = RectF()
    private val delayHitRect = RectF()
    private var latencyVisible = false
    private var testingTouch = false

    constructor(context: Context) : this(context, ProxyViewConfig(context, 2))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val state = state ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val config = state.config
        val density = resources.displayMetrics.density

        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED ->
                resources.displayMetrics.widthPixels
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY ->
                MeasureSpec.getSize(widthMeasureSpec)
            else ->
                throw IllegalArgumentException("invalid measure spec")
        }

        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = config.textSize
        textPaint.getFontMetrics(textMetrics)
        val titleHeight = textMetrics.descent - textMetrics.ascent
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = config.subtitleTextSize
        textPaint.getFontMetrics(textMetrics)
        val subtitleHeight = textMetrics.descent - textMetrics.ascent
        textPaint.typeface = medium
        textPaint.textSize = config.delayTextSize
        val latencyHeight = maxOf(22f * density, textPaint.descent() - textPaint.ascent())
        val rowGap = (if (config.proxyLine == 1) 2f else 6f) * density
        val verticalPadding = (if (config.proxyLine == 1) 6f else 10f) * density

        val exceptHeight = (config.layoutPadding * 2 +
                verticalPadding * 2 +
                titleHeight +
                rowGap +
                maxOf(subtitleHeight, latencyHeight)).toInt()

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

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val model = state ?: return
        info.isSelected = model.selected
        if (contentDescription.isNullOrEmpty())
            info.contentDescription = listOf(model.title, model.subtitle, model.delayText).joinToString(", ")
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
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
        val pad = state.config.layoutPadding
        val radius = state.config.cardRadius
        cardPath.rewind()
        cardPath.addRoundRect(pad, pad, width - pad, height - pad, radius, radius, Path.Direction.CW)
        canvas.drawPath(cardPath, paint)
        canvas.clipPath(cardPath)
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
        val unknown = !state.testing && state.delay !in 1..Short.MAX_VALUE
        textPaint.textSize = config.delayTextSize
        textPaint.typeface = medium
        val delayText = state.delayText
        val delayWidth = if (unknown) 18f * density else textPaint.measureText(delayText)
        val latencyHeight = maxOf(22f * density, textPaint.descent() - textPaint.ascent())
        val latencyWidth = delayWidth.coerceAtMost((right - left).coerceAtLeast(0f))
        val latencyLeft = if (rtl) left else right - latencyWidth
        latencyRect.set(latencyLeft, bottom - latencyHeight, latencyLeft + latencyWidth, bottom)
        latencyVisible = true

        val badgeSize = if (state.selected) 18f * density else 0f
        val titleMaxWidth = (right - left -
                if (state.selected) badgeSize + 8f * density else 0f)
            .coerceAtLeast(0f)
        val subtitleMaxWidth = (right - left - latencyWidth - 6f * density).coerceAtLeast(0f)

        // Title: single line, ellipsized, never under the check badge.
        textPaint.textSize = config.textSize
        textPaint.typeface = Typeface.DEFAULT
        val title = TextUtils.ellipsize(
            state.title, textPaint, titleMaxWidth, TextUtils.TruncateAt.END
        ).toString()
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
        val subtitle = TextUtils.ellipsize(
            state.subtitle, textPaint, subtitleMaxWidth, TextUtils.TruncateAt.END
        ).toString()
        textPaint.getFontMetrics(textMetrics)
        val subtitleBaseline =
            rowCenterY - (textMetrics.ascent + textMetrics.descent) / 2
        textPaint.color = if (state.selected) {
            Color.argb(
                0xCC,
                Color.red(state.controls),
                Color.green(state.controls),
                Color.blue(state.controls)
            )
        } else {
            config.unselectedSubtitle
        }
        canvas.drawText(subtitle, start, subtitleBaseline, textPaint)

        // Selected check badge, top-end, centred on the title row.
        if (state.selected) {
            val cx = if (rtl) left + badgeSize / 2 else right - badgeSize / 2
            val cy = top + titleHeight / 2
            paint.reset()
            paint.isAntiAlias = true
            paint.color = Color.argb(0x33, 0xFF, 0xFF, 0xFF)
            canvas.drawCircle(cx, cy, badgeSize / 2, paint)
            paint.color = config.selectedControl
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
            state.selected -> config.selectedControl
            state.testing || state.delay == 0 -> config.unselectedSubtitle
            unknown -> config.delayBad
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
        } else {
            textPaint.textSize = config.delayTextSize
            textPaint.typeface = medium
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = delayColor
            textPaint.getFontMetrics(textMetrics)
            canvas.drawText(TextUtils.ellipsize(delayText, textPaint, latencyWidth + 0.5f,
                TextUtils.TruncateAt.END).toString(), latencyRect.centerX(),
                rowCenterY - (textMetrics.ascent + textMetrics.descent) / 2, textPaint)
        }
    }
}

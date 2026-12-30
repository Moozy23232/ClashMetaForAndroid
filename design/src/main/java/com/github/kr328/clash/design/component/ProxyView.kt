package com.github.kr328.clash.design.component

import android.animation.AnimatorInflater
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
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

    /** Invoked when the delay pill (not the card body) is tapped. */
    var onDelayClick: (() -> Unit)? = null

    private val delayPillRect = RectF()
    private var delayPillVisible = false
    private var touchStartedOnPill = false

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

        val paint = state.paint
        paint.reset()
        paint.textSize = config.textSize
        val titleHeight = paint.fontMetrics.let { it.descent - it.ascent }
        paint.textSize = config.subtitleTextSize
        val subtitleHeight = paint.fontMetrics.let { it.descent - it.ascent }
        val pillHeight = 22f * density
        val rowGap = 6f * density
        val verticalPadding = 10f * density

        val exceptHeight = (config.layoutPadding * 2 +
                verticalPadding * 2 +
                titleHeight +
                rowGap +
                maxOf(subtitleHeight, pillHeight)).toInt()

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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        // Generous hit area around the pill so it is easy to tap.
        val hit = RectF(delayPillRect).apply {
            inset(-10f * density, -10f * density)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartedOnPill = delayPillVisible &&
                        onDelayClick != null &&
                        hit.contains(event.x, event.y)
                if (touchStartedOnPill) {
                    // Consume so the card itself is not selected/pressed.
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (touchStartedOnPill) {
                    touchStartedOnPill = false
                    if (hit.contains(event.x, event.y)) {
                        onDelayClick?.invoke()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                touchStartedOnPill = false
            }
        }

        return super.onTouchEvent(event)
    }

    override fun draw(canvas: Canvas) {
        val state = state ?: return super.draw(canvas)

        if (state.update(false))
            postInvalidate()

        val width = width.toFloat()
        val height = height.toFloat()

        val paint = state.paint

        paint.reset()

        paint.color = state.background
        paint.style = Paint.Style.FILL

        // draw background
        canvas.apply {
            if (state.config.proxyLine == 1) {
                drawRect(0f, 0f, width, height, paint)
            } else {
                val path = state.path

                path.reset()

                path.addRoundRect(
                    state.config.layoutPadding,
                    state.config.layoutPadding,
                    width - state.config.layoutPadding,
                    height - state.config.layoutPadding,
                    state.config.cardRadius,
                    state.config.cardRadius,
                    Path.Direction.CW,
                )

                paint.setShadowLayer(
                    state.config.cardRadius,
                    state.config.cardOffset,
                    state.config.cardOffset,
                    state.config.shadow
                )

                drawPath(path, paint)

                if (!state.selected) {
                    paint.clearShadowLayer()
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = resources.displayMetrics.density
                    paint.color = state.config.cardStroke
                    drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                }

                clipPath(path)
            }
        }

        super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val state = state ?: return
        val config = state.config
        val paint = state.paint
        val density = resources.displayMetrics.density

        val width = width.toFloat()
        val height = height.toFloat()
        val pad = config.layoutPadding
        val content = config.contentPadding
        val left = pad + content
        val right = width - pad - content
        val verticalPadding = 10f * density
        val top = pad + verticalPadding
        val bottom = height - pad - verticalPadding

        // Delay pill metrics (FlClash: delay graded <600 good, >=600 warn,
        // unknown/testing neutral). Pill is always shown so it can be
        // tapped to test this single node.
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        textPaint.textSize = config.delayTextSize
        textPaint.typeface = Typeface.DEFAULT_BOLD
        val delayText = state.delayText.ifEmpty { "—" }
        val delayTextWidth = textPaint.measureText(delayText)
        val pillHeight = 22f * density
        val pillWidth = delayTextWidth + 18f * density
        val pillRight = right
        val pillBottom = bottom
        val pillTop = pillBottom - pillHeight
        val pillLeft = pillRight - pillWidth
        delayPillRect.set(pillLeft, pillTop, pillRight, pillBottom)
        delayPillVisible = true

        val badgeSize = if (state.selected) 18f * density else 0f
        val titleMaxWidth = (right - left -
                if (state.selected) badgeSize + 8f * density else 0f)
            .coerceAtLeast(0f)
        val subtitleMaxWidth = (pillLeft - 8f * density - left).coerceAtLeast(0f)

        // Title: single line, ellipsized, never under the check badge.
        textPaint.textSize = config.textSize
        textPaint.typeface = Typeface.DEFAULT_BOLD
        val title = TextUtils.ellipsize(
            state.title, textPaint, titleMaxWidth, TextUtils.TruncateAt.END
        ).toString()
        val titleMetrics = textPaint.fontMetrics
        val titleBaseline = top - titleMetrics.ascent
        textPaint.color = state.controls
        canvas.drawText(title, left, titleBaseline, textPaint)

        // Second row: subtitle and delay pill share one centre line.
        val rowCenterY = pillTop + pillHeight / 2
        textPaint.textSize = config.subtitleTextSize
        textPaint.typeface = Typeface.DEFAULT
        val subtitle = TextUtils.ellipsize(
            state.subtitle, textPaint, subtitleMaxWidth, TextUtils.TruncateAt.END
        ).toString()
        val subtitleMetrics = textPaint.fontMetrics
        val subtitleBaseline =
            rowCenterY - (subtitleMetrics.ascent + subtitleMetrics.descent) / 2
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
        canvas.drawText(subtitle, left, subtitleBaseline, textPaint)

        // Selected check badge, top-end, centred on the title row.
        if (state.selected) {
            val cx = right - badgeSize / 2
            val cy = top + (titleMetrics.descent - titleMetrics.ascent) / 2
            paint.reset()
            paint.isAntiAlias = true
            paint.color = Color.argb(0x33, 0xFF, 0xFF, 0xFF)
            canvas.drawCircle(cx, cy, badgeSize / 2, paint)
            paint.color = config.selectedControl
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            val check = Path().apply {
                moveTo(cx - badgeSize * 0.22f, cy)
                lineTo(cx - badgeSize * 0.06f, cy + badgeSize * 0.16f)
                lineTo(cx + badgeSize * 0.24f, cy - badgeSize * 0.18f)
            }
            canvas.drawPath(check, paint)
            paint.style = Paint.Style.FILL
        }

        // Delay pill, bottom-end, centred on the subtitle row.
        val delayColor = when {
            state.selected -> config.selectedControl
            state.testing -> config.unselectedSubtitle
            state.delay in 1 until 600 -> config.delayGood
            state.delay >= 600 -> config.delayWarn
            else -> config.delayBad
        }
        paint.reset()
        paint.isAntiAlias = true
        paint.color = Color.argb(
            0x26,
            Color.red(delayColor),
            Color.green(delayColor),
            Color.blue(delayColor)
        )
        canvas.drawRoundRect(
            delayPillRect,
            pillHeight / 2,
            pillHeight / 2,
            paint
        )
        textPaint.textSize = config.delayTextSize
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.color = delayColor
        val delayMetrics = textPaint.fontMetrics
        canvas.drawText(
            delayText,
            pillLeft + (pillWidth - delayTextWidth) / 2,
            rowCenterY - (delayMetrics.ascent + delayMetrics.descent) / 2,
            textPaint
        )
    }
}

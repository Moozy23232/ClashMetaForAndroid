package com.github.kr328.clash.design.component

import android.animation.AnimatorInflater
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.github.kr328.clash.design.R
import com.github.kr328.clash.common.compat.getDrawableCompat
import com.github.kr328.clash.design.store.UiStore

class ProxyView(
    context: Context,
    config: ProxyViewConfig,
) : View(context) {

    init {
        background = context.getDrawableCompat(config.clickableBackground)
        stateListAnimator =
            AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
    }

    var state: ProxyViewState? = null
    constructor(context: Context) : this(context, ProxyViewConfig(context, 2))
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val state = state ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED ->
                resources.displayMetrics.widthPixels
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY ->
                MeasureSpec.getSize(widthMeasureSpec)
            else ->
                throw IllegalArgumentException("invalid measure spec")
        }

        state.paint.apply {
            reset()

            textSize = state.config.textSize

            getTextBounds("Stub!", 0, 1, state.rect)
        }

        val textHeight = state.rect.height()
        val exceptHeight = (state.config.layoutPadding * 2 +
                state.config.contentPadding * 2 +
                textHeight * 2 +
                state.config.textMargin).toInt()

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
            if (state.config.proxyLine==1) {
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

        // Delay pill metrics (FlClash: delay graded <600 good, >=600 warn, <0 bad)
        paint.reset()
        paint.isAntiAlias = true
        paint.textSize = config.textSize * 0.92f
        paint.typeface = Typeface.DEFAULT_BOLD
        val showDelay = state.delayText.isNotEmpty()
        val delayTextWidth = if (showDelay) paint.measureText(state.delayText) else 0f
        val pillHeight = 20f * density
        val pillWidth = if (showDelay) delayTextWidth + 16f * density else 0f

        val badgeSize = if (state.selected) 18f * density else 0f
        val titleMaxWidth = (right - left - badgeSize - config.textMargin).coerceAtLeast(0f)
        val subtitleMaxWidth =
            (right - left - pillWidth - config.textMargin).coerceAtLeast(0f)

        paint.textSize = config.textSize
        paint.typeface = Typeface.DEFAULT_BOLD
        val titleCount = paint.breakText(state.title, false, titleMaxWidth, null)
        paint.typeface = Typeface.DEFAULT
        val subtitleCount = paint.breakText(state.subtitle, false, subtitleMaxWidth, null)

        val textOffset = (paint.descent() + paint.ascent()) / 2
        val titleY = pad + (height - pad * 2) / 3f - textOffset
        val subtitleY = pad + (height - pad * 2) / 3f * 2 - textOffset

        // Title
        paint.reset()
        paint.isAntiAlias = true
        paint.textSize = config.textSize
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.color = state.controls
        canvas.drawText(state.title, 0, titleCount, left, titleY, paint)

        // Subtitle (secondary tone unless selected)
        paint.typeface = Typeface.DEFAULT
        paint.color = if (state.selected) {
            Color.argb(
                0xCC,
                Color.red(state.controls),
                Color.green(state.controls),
                Color.blue(state.controls)
            )
        } else {
            config.unselectedSubtitle
        }
        canvas.drawText(state.subtitle, 0, subtitleCount, left, subtitleY, paint)

        // Selected check badge, top-end
        if (state.selected) {
            val cx = right - badgeSize / 2
            val cy = pad + content / 2 + badgeSize / 2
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

        // Delay pill, bottom-end
        if (showDelay) {
            val delayColor = when {
                state.selected -> config.selectedControl
                state.delay < 0 -> config.delayBad
                state.delay < 600 -> config.delayGood
                else -> config.delayWarn
            }
            val pillRight = right
            val pillBottom = height - pad - content / 2
            val pillTop = pillBottom - pillHeight
            val pillLeft = pillRight - pillWidth
            paint.color = Color.argb(
                0x26,
                Color.red(delayColor),
                Color.green(delayColor),
                Color.blue(delayColor)
            )
            canvas.drawRoundRect(
                RectF(pillLeft, pillTop, pillRight, pillBottom),
                pillHeight / 2,
                pillHeight / 2,
                paint
            )
            paint.color = delayColor
            paint.textSize = config.textSize * 0.92f
            paint.typeface = Typeface.DEFAULT_BOLD
            val pillTextOffset = (paint.descent() + paint.ascent()) / 2
            canvas.drawText(
                state.delayText,
                pillLeft + (pillWidth - delayTextWidth) / 2,
                pillTop + pillHeight / 2 - pillTextOffset,
                paint
            )
        }
    }
}

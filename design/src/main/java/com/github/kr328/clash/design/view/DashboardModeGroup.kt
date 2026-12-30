package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Only the paint transform follows the finger. Android still dispatches clicks, focus,
 * accessibility actions and vertical scrolling against the original three rectangles.
 */
class DashboardModeGroup(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val resting = context.resolveThemedColor(R.attr.dashCardInner)
    private val selected = context.resolveThemedColor(R.attr.dashAccent)
    private val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)
    private val onAccent = context.resolveThemedColor(R.attr.dashOnAccentColor)
    private val segments = mutableListOf<Segment>()
    private var confirmed = View.NO_ID
    private var selecting = 1f
    private var raised = -1
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var originX = 0f
    private var originY = 0f
    private var moved = false
    private var finishTap = false
    internal var followsScroll = false
        private set
    private var releasingFor = 0.0
    private val lift = Spring()
    private val pullX = Spring()
    private val pullY = Spring()
    private var lastFrame = 0L
    private var scale = 1f
    internal var ticking = false
        private set

    init {
        clipChildren = false
        isChildrenDrawingOrderEnabled = true
        isMotionEventSplittingEnabled = false
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        for (i in 0 until childCount) segments += Segment(getChildAt(i) as LinearLayout, i)
        paintSelection()
    }

    private inner class Segment(val button: LinearLayout, val index: Int) {
        val fill = GradientDrawable()
        val corners = FloatArray(8)
        var from = 0f
        var amount = 0f
        private var ink: Int? = null

        init {
            button.background = fill
            button.setOnFocusChangeListener { _, focused ->
                fill.setStroke(if (focused && !isInTouchMode) context.dp(2) else 0, ink ?: secondary)
            }
        }

        fun paint(progress: Float) {
            val target = if (button.isSelected) 1f else 0f
            amount = from + (target - from) * progress
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val inside = (12f + 14f * amount) * density
            val start = if (index == 0) 26f * density else inside
            val end = if (index == childCount - 1) 26f * density else inside
            corners[0] = if (rtl) end else start
            corners[1] = corners[0]
            corners[2] = if (rtl) start else end
            corners[3] = corners[2]
            corners[4] = corners[2]
            corners[5] = corners[2]
            corners[6] = corners[0]
            corners[7] = corners[0]
            fill.cornerRadii = corners
            val surface = ColorUtils.blendARGB(resting, selected, amount)
            fill.setColor(surface)
            // Switch foregrounds at a readable contrast, never fade labels into the surface.
            val color = when {
                amount < 0.5f && ColorUtils.calculateContrast(secondary, surface) >= 4.5 -> secondary
                ColorUtils.calculateContrast(onAccent, surface) >= 4.5 -> onAccent
                ColorUtils.calculateContrast(secondary, surface) >= 4.5 -> secondary
                ColorUtils.calculateContrast(Color.BLACK, surface) >= 4.5 -> Color.BLACK
                else -> Color.WHITE
            }
            if (color == ink) return
            ink = color
            button.getChildAt(0).backgroundTintList = ColorStateList.valueOf(color)
            (button.getChildAt(1) as TextView).setTextColor(color)
            if (button.isFocused && !isInTouchMode) fill.setStroke(context.dp(2), color)
        }
    }

    /** Only confirmed mode updates reach this entry point. Pressing alone cannot select. */
    internal fun showMode(id: Int) {
        if (id == confirmed) return
        val animate = confirmed != View.NO_ID && motionAllowed()
        confirmed = id
        segments.forEach {
            it.from = it.amount
            it.button.isSelected = it.button.id == id
        }
        selecting = if (animate) 0f else 1f
        paintSelection()
        if (animate) startFrames()
    }

    private fun paintSelection() {
        val t = 1f - selecting
        segments.forEach { it.paint(1f - t * t * t) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) paintSelection()
    }

    private fun motionAllowed(): Boolean {
        if (!isAttachedToWindow || !isLaidOut || !isShown || windowVisibility != VISIBLE) return false
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return false
        scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        return scale > 0f
    }

    private fun startFrames() {
        if (ticking) return
        ticking = true
        lastFrame = SystemClock.uptimeMillis()
        postOnAnimation(frame)
    }

    private val frame = object : Runnable {
        override fun run() {
            if (!ticking) return
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return settle()
            val now = SystemClock.uptimeMillis()
            val step = (now - lastFrame) / (1000.0 * scale)
            lastFrame = now
            val releasing = pointer == MotionEvent.INVALID_POINTER_ID && !finishTap
            if (releasing) releasingFor += step
            if (releasing && releasingFor >= 0.32) {
                lift.reset()
                pullX.reset()
                pullY.reset()
            } else {
                lift.advance(step, false, releasing)
                pullX.advance(step, !releasing, releasing)
                pullY.advance(step, !releasing, releasing)
            }
            if (finishTap && lift.position >= 0.975) {
                finishTap = false
                releasingFor = 0.0
                lift.target = 0.0
            }
            if (selecting < 1f) {
                selecting = minOf(1f, selecting + (step / 0.24).toFloat())
                paintSelection()
            }
            if (lift.still && lift.target == 0.0 && pullX.still && pullY.still) raised = -1
            invalidate()
            ticking = !lift.still || !pullX.still || !pullY.still || selecting < 1f
            if (ticking) postOnAnimation(this)
        }
    }

    private fun release(tap: Boolean) {
        followsScroll = false
        releasingFor = 0.0
        pointer = MotionEvent.INVALID_POINTER_ID
        pullX.target = 0.0
        pullY.target = 0.0
        finishTap = raised >= 0 && tap && lift.position < 0.975
        if (!finishTap) lift.target = 0.0
        if (raised >= 0) startFrames()
    }

    private fun cancelClick(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        moved = true
    }

    private fun follow(event: MotionEvent) {
        if (raised < 0) return
        val child = getChildAt(raised)
        val limit = minOf(child.width, child.height) * 7.0 / 32
        if (limit <= 0.0) return
        fun pull(delta: Float) = sign(delta) * limit * (1 - 1 / (abs(delta) * 0.55 / limit + 1))
        pullX.target = pull(event.rawX - originX)
        pullY.target = pull(event.rawY - originY)
        startFrames()
    }

    internal fun takeOverScroll(event: MotionEvent): Boolean {
        if (pointer == MotionEvent.INVALID_POINTER_ID || raised < 0 || event.pointerCount != 1) return false
        followsScroll = true
        follow(event)
        return true
    }

    internal fun continueScroll(event: MotionEvent): Boolean {
        if (!followsScroll) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(event)
            MotionEvent.ACTION_UP -> release(false)
            else -> settle()
        }
        return followsScroll
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val handled = super.dispatchTouchEvent(event)
            if (!handled) return false
            val index = segments.indexOfFirst {
                val b = it.button
                b.isEnabled && b.visibility == VISIBLE && event.x >= b.left && event.x < b.right &&
                    event.y >= b.top && event.y < b.bottom
            }
            if (index < 0) return true
            pointer = event.getPointerId(0)
            originX = event.rawX
            originY = event.rawY
            followsScroll = false
            moved = false
            finishTap = false
            if (motionAllowed()) {
                if (raised != index) {
                    lift.reset()
                    pullX.reset()
                    pullY.reset()
                }
                raised = index
                lift.position = maxOf(0.055, lift.position)
                lift.target = 1.0
                invalidate()
                startFrames()
            }
            return true
        }
        if (pointer == MotionEvent.INVALID_POINTER_ID) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (!moved) cancelClick(event)
            if (followsScroll && event.actionMasked == MotionEvent.ACTION_CANCEL) return true
            settle()
            return true
        }
        val idx = event.findPointerIndex(pointer)
        if (idx < 0) {
            if (!moved) cancelClick(event)
            release(false)
            return true
        }
        val dx = event.rawX - originX
        val dy = event.rawY - originY
        if (!moved && dx * dx + dy * dy > slop * slop) cancelClick(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) follow(event)
        if (!moved) super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) release(!moved)
        return true
    }

    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int = when {
        raised < 0 || raised >= childCount || drawingPosition < raised -> drawingPosition
        drawingPosition == childCount - 1 -> raised
        else -> drawingPosition + 1
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (raised < 0 || child !== getChildAt(raised) || child.width == 0 || child.height == 0)
            return super.drawChild(canvas, child, drawingTime)
        val dx = pullX.position.toFloat()
        val dy = pullY.position.toFloat()
        val swell = 1f + lift.position.toFloat() * minOf(0.25f, 16f * density / maxOf(child.width, child.height))
        val save = canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(swell * (1f + 0.5f * abs(dx) / child.width),
            swell * (1f + 0.5f * abs(dy) / child.height),
            child.left + child.width / 2f, child.top + child.height / 2f)
        val drawn = super.drawChild(canvas, child, drawingTime)
        canvas.restoreToCount(save)
        return drawn
    }

    internal fun finishPreviousPress() {
        if (raised < 0 || pointer != MotionEvent.INVALID_POINTER_ID) return
        raised = -1
        finishTap = false
        lift.reset()
        pullX.reset()
        pullY.reset()
        // Keep the independent transition to a confirmed mode, if any.
        if (selecting >= 1f) {
            ticking = false
            removeCallbacks(frame)
        }
        invalidate()
    }

    internal fun settle() {
        if (pointer != MotionEvent.INVALID_POINTER_ID && !moved) {
            val time = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super.dispatchTouchEvent(event)
            event.recycle()
        }
        removeCallbacks(frame)
        ticking = false
        raised = -1
        followsScroll = false
        pointer = MotionEvent.INVALID_POINTER_ID
        finishTap = false
        lift.reset()
        pullX.reset()
        pullY.reset()
        selecting = 1f
        paintSelection()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        settle()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && isAttachedToWindow) settle()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && !isShown) settle()
    }

    /** Analytic damped spring. Retargeting keeps the current velocity across input frames. */
    private class Spring {
        var position = 0.0
        var target = 0.0
        private var speed = 0.0
        val still get() = target == position && speed == 0.0

        fun reset() {
            target = 0.0
            position = 0.0
            speed = 0.0
        }

        fun advance(dt: Double, tracking: Boolean, releasing: Boolean) {
            if (still) return
            val omega = when {
                tracking -> 2 * PI / 0.12
                releasing -> 34.0
                else -> sqrt(311.0)
            }
            val decay = when {
                tracking -> omega
                releasing -> omega * 0.5
                else -> omega * 0.593
            }
            val w = sqrt(omega * omega - decay * decay)
            val x = position - target
            val e = exp(-decay * dt)
            val c = cos(w * dt)
            val s = if (w == 0.0) dt else sin(w * dt) / w
            position = target + e * (x * c + (speed + decay * x) * s)
            speed = e * (speed * c - (decay * speed + omega * omega * x) * s)
            if (abs(position - target) < 0.001 && abs(speed) < 0.001 * omega) {
                position = target
                speed = 0.0
            }
        }
    }
}

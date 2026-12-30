package com.github.kr328.clash.design.view

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.view.OneShotPreDrawListener
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.adapter.SlidingPageAdapter
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Move two live pages after the pager has laid out the real destination. The pager
 * never selects a neighbour, and manual drags keep ViewPager2's own scroll physics.
 */
open class PageSlideHost @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var transition: Slide? = null
    private var interrupted = false
    private var startX = 0f
    private var startY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    internal fun select(pager: ViewPager2, target: Int, animate: Boolean = true) {
        val from = pager.currentItem
        if (from == target) return
        val previous = transition
        // A second tap before the next traversal must start from the last page
        // actually shown, not from a pending destination that has never been drawn.
        val start = previous?.takeIf { it.waiting }?.from ?: from
        settle()
        if (!animate || start == target || !isShown || !isLaidOut || pager.width <= 0 ||
            pager.scrollState != ViewPager2.SCROLL_STATE_IDLE ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) ||
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        ) {
            pager.setCurrentItem(target, false)
            return
        }
        val slide = Slide(pager, start, target)
        transition = slide
        slide.prepare()
    }

    internal fun settle() {
        val slide = transition ?: return
        transition = null
        slide.release()
    }

    private inner class Slide(val pager: ViewPager2, val from: Int, val target: Int) {
        private val list = pager.getChildAt(0) as RecyclerView
        private val pages = pager.adapter as? SlidingPageAdapter<*>
        private val limit = pager.offscreenPageLimit
        private val direction = target.compareTo(from)
        private val slot = if (pages == null) from else target - direction
        private var listener: OneShotPreDrawListener? = null
        private var animator: ValueAnimator? = null
        private var outgoing: View? = null
        private var incoming: View? = null
        val waiting get() = outgoing == null

        fun prepare() {
            if (pages != null) {
                list.itemAnimator = null
                if (limit < 1) pager.offscreenPageLimit = 1
                pages.placeSource(from, slot)
            }
            pager.setCurrentItem(target, false)
            listener = OneShotPreDrawListener.add(pager) {
                if (transition !== this) return@add
                listener = null
                val old = list.findViewHolderForAdapterPosition(slot)
                val new = list.findViewHolderForAdapterPosition(target)
                if (old == null || new == null || new.itemView.left != 0 ||
                    (pages != null && (old.itemId != from.toLong() || new.itemId != target.toLong()))) {
                    settle()
                    return@add
                }
                outgoing = old.itemView
                incoming = new.itemView
                val distance = if (layoutDirection == LAYOUT_DIRECTION_RTL) -direction else direction
                fun move(progress: Float) {
                    // Round only once so both edges meet exactly, including on RTL devices.
                    val dx = (pager.width * progress).roundToInt() * distance
                    old.itemView.translationX = (-old.itemView.left - dx).toFloat()
                    new.itemView.translationX = (distance * pager.width - dx).toFloat()
                    if (pages == null) {
                        old.itemView.alpha = 1f - 0.06f * progress
                        new.itemView.alpha = 0.94f + 0.06f * progress
                    }
                }
                move(0f)
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 300
                    interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
                    addUpdateListener { move(it.animatedFraction) }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (transition === this@Slide) settle()
                        }
                    })
                    start()
                }
            }
        }

        fun release() {
            listener?.removeListener()
            animator?.cancel()
            outgoing?.apply { translationX = 0f; alpha = 1f }
            incoming?.apply { translationX = 0f; alpha = 1f }
            pages?.restoreOrder()
            if (pager.offscreenPageLimit != limit) pager.offscreenPageLimit = limit
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                interrupted = transition != null
                startX = event.x
                startY = event.y
                settle()
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - startX) > slop || abs(event.y - startY) > slop) interrupted = false
            }
            MotionEvent.ACTION_UP -> if (interrupted) {
                // A tap on a moving node stops the slide without activating a different
                // node under the finger. A real drag gets its entire gesture stream.
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w != oldw) settle()
        super.onSizeChanged(w, h, oldw, oldh)
    }

    override fun onDetachedFromWindow() {
        settle()
        super.onDetachedFromWindow()
    }
}

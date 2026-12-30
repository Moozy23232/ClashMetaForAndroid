package com.github.kr328.clash.design.view

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Picture
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.view.OneShotPreDrawListener
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import kotlin.math.abs

/**
 * The adapter and group indices stay in their real order. Far tab clicks
 * jump straight to the destination behind a single recording of the old
 * viewport. The old and new pages then travel exactly one width together.
 */
internal class ProxyGroupHost @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var outgoing: Picture? = null
    private var slide: ValueAnimator? = null
    private val dropStaleFrame = Runnable { finishSlide() }
    private var offset = 0f
    private var target = -1
    private var direction = 1
    private lateinit var loaded: BooleanArray
    private var suppressTap = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    fun bind(pager: ViewPager2, tabs: TabLayout, initial: Int, selected: (Int) -> Unit) {
        loaded = BooleanArray(tabs.tabCount)
        pager.setCurrentItem(initial, false)
        tabs.selectTab(tabs.getTabAt(initial))
        OneShotPreDrawListener.add(tabs) {
            if (pager.currentItem == initial) tabs.setScrollPosition(initial, 0f, true)
        }

        // Only a finger-driven scroll should move the chip strip through
        // intermediate positions. Tab clicks already have a selected chip.
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            private var swiping = false

            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                    finishSlide()
                    swiping = true
                } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    swiping = false
                }
            }

            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                if (swiping) tabs.setScrollPosition(position, positionOffset, true)
            }

            override fun onPageSelected(position: Int) {
                if (position != pager.currentItem) return
                if (position != tabs.selectedTabPosition) {
                    tabs.selectTab(tabs.getTabAt(position), !swiping)
                }
                selected(position)
            }
        })
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val from = pager.currentItem
                val to = tab.position
                if (from == to) return
                if (abs(from - to) == 1 && outgoing == null && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
                    pager.setCurrentItem(to, true)
                    return
                }
                // Never call smoothScrollToPosition for a multi-page trip:
                // ViewPager2 otherwise jumps near the target, then scrolls
                // through up to three unrelated pages, even after another tap.
                if (outgoing == null && canRecord()) {
                    val frame = Picture()
                    val canvas = frame.beginRecording(width, height)
                    try {
                        pager.draw(canvas)
                    } finally {
                        frame.endRecording()
                    }
                    outgoing = frame
                    direction = if ((to > from) == (layoutDirection == View.LAYOUT_DIRECTION_LTR)) 1 else -1
                }
                if (outgoing != null && !loaded[to]) {
                    // A slow or failed reload must not leave stale cards over
                    // a different group indefinitely.
                    stopAnimator()
                    removeCallbacks(dropStaleFrame)
                    postDelayed(dropStaleFrame, 1_000L)
                }
                target = to
                pager.setCurrentItem(to, false)
                invalidate()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    fun groupLoaded(index: Int) {
        loaded[index] = true
        if (target == index) invalidate()
    }

    private fun canRecord(): Boolean =
        width > 0 && height > 0 && isShown &&
            (Build.VERSION.SDK_INT >= 23 || !isHardwareAccelerated) &&
            (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())

    override fun dispatchDraw(canvas: Canvas) {
        val frame = outgoing ?: return super.dispatchDraw(canvas)
        // Start only after the real destination has been bound and laid out.
        // A quick retarget reuses the original recording, never a stack of pages.
        if (slide == null && loaded[target]) {
            removeCallbacks(dropStaleFrame)
            slide = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 230L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    offset = it.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finishSlide()
                })
            }
            slide?.start()
        }
        val shift = (offset * width).toInt() * direction
        val checkpoint = canvas.save()
        canvas.translate(-shift.toFloat(), 0f)
        canvas.drawPicture(frame)
        canvas.translate((direction * width).toFloat(), 0f)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    private fun finishSlide() {
        if (outgoing == null) return
        outgoing = null
        target = -1
        removeCallbacks(dropStaleFrame)
        stopAnimator()
    }

    private fun stopAnimator() {
        slide?.removeAllListeners()
        slide?.cancel()
        slide = null
        offset = 0f
        invalidate()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // A finger can take over immediately, but a tap on an outgoing
        // card must not select or speed-test a different card underneath.
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                suppressTap = outgoing != null
                downX = event.x
                downY = event.y
                finishSlide()
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) {
                suppressTap = false
            }
            MotionEvent.ACTION_UP -> if (suppressTap) {
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        finishSlide()
    }

    override fun onDetachedFromWindow() {
        finishSlide()
        super.onDetachedFromWindow()
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.absoluteValue

/**
 * Host for a page that itself scrolls horizontally (proxy group pager +
 * chips) inside the shell's horizontal tab pager. Keeps the gesture for the
 * inner scrollers while they can still move in that direction, and releases
 * it to the shell pager at the edges so tab swiping still works.
 */
class HorizontalScrollableHost @JvmOverloads constructor(
    context: Context,
    attributeSet: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : FrameLayout(context, attributeSet, defStyleAttr, defStyleRes) {
    /** (touchX, touchY, deltaX) -> inner content can consume this swipe. */
    var canConsumeSwipe: ((Float, Float, Float) -> Boolean)? = null

    private var initialX = 0f
    private var initialY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val parentView = parent ?: return super.onInterceptTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                initialX = ev.x
                initialY = ev.y
                parentView.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - initialX
                val dy = ev.y - initialY

                if (dx.absoluteValue > touchSlop &&
                    dx.absoluteValue > dy.absoluteValue
                ) {
                    val consume = canConsumeSwipe?.invoke(initialX, initialY, dx) ?: false
                    if (!consume) {
                        // At the inner edge: let the shell pager take over.
                        parentView.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parentView.requestDisallowInterceptTouchEvent(false)
            }
        }

        return super.onInterceptTouchEvent(ev)
    }
}

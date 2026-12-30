package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R

/**
 * The list owns the gesture after an unhandled down on a card. Observe that stream
 * without making passive content clickable, intercepting scroll or injecting events.
 */
internal class DashboardSurfacePress(private val list: DashboardList) : Runnable {
    private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
    private val compress = DecelerateInterpolator(1.5f)
    private val rebound = AnimationUtils.loadInterpolator(list.context, R.anim.press_rebound)
    private var originX = 0f
    private var originY = 0f
    private var target: View? = null
    private var start = 0L
    private var release = 0L
    private var durationScale = 1f

    fun begin(card: View, event: MotionEvent) {
        if (!list.pageSelected || list.scrollState != RecyclerView.SCROLL_STATE_IDLE ||
            list.windowVisibility != View.VISIBLE || !motionEnabled()) return
        durationScale = Settings.Global.getFloat(list.context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (durationScale <= 0f) return
        reset()
        target = card
        originX = event.rawX
        originY = event.rawY
        start = SystemClock.uptimeMillis()
        list.postOnAnimation(this)
    }

    fun observe(event: MotionEvent) {
        if (target == null) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset()
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val dx = event.rawX - originX
                val dy = event.rawY - originY
                if (dx * dx + dy * dy > slop * slop || event.pointerCount != 1) {
                    reset()
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    // Finish the short compression even if down and up arrive in one frame.
                    release = maxOf(SystemClock.uptimeMillis(), start + (95 * durationScale).toLong())
                    list.removeCallbacks(this)
                    list.postOnAnimation(this)
                }
            }
        }
    }

    private fun motionEnabled() = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    override fun run() {
        val card = target ?: return
        if (!motionEnabled() || !card.isShown) return reset()
        val now = SystemClock.uptimeMillis()
        val down = (now - start) / (95 * durationScale)
        val amount = if (release != 0L && now >= release) {
            val up = (now - release) / (230 * durationScale)
            if (up >= 1f) return reset()
            1f - rebound.getInterpolation(up)
        } else compress.getInterpolation(down.coerceIn(0f, 1f))
        card.scaleX = 1f - 0.025f * amount
        card.scaleY = card.scaleX
        // No callbacks while a finger rests on the compressed surface.
        if (down < 1f || release != 0L) list.postOnAnimation(this)
    }

    fun unbind(container: View) {
        if (target?.parent === container) reset()
    }

    fun reset() {
        val card = target ?: return
        target = null
        release = 0L
        list.removeCallbacks(this)
        card.scaleX = 1f
        card.scaleY = 1f
    }
}

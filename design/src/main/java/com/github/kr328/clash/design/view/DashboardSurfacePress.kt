package com.github.kr328.clash.design.view

import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.github.kr328.clash.design.R
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Observe one surface for the full list gesture. Never claim a touch or send a click. */
internal class DashboardSurfacePress(private val list: DashboardList) : Runnable {
    private var target: View? = null
    private var previousAnimator: StateListAnimator? = null
    private var start = 0L
    private var release = 0L
    private var durationScale = 1f
    private var from = 1f

    // The root of a profile or group card is clickable too. A nested control gets its
    // own press feedback, the rest of the root uses the same motion as a passive card.
    private fun onControl(parent: View, x: Float, y: Float): Boolean {
        if (parent !is ViewGroup) return false
        for (i in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val localX = x + parent.scrollX - child.x
            val localY = y + parent.scrollY - child.y
            if (localX < 0f || localY < 0f || localX >= child.width || localY >= child.height) continue
            if (child.isClickable || child.isLongClickable || onControl(child, localX, localY)) return true
        }
        return false
    }

    fun begin(card: View, x: Float, y: Float) {
        if (!list.pageSelected || list.windowVisibility != View.VISIBLE || !motionEnabled()) return
        if (onControl(card, x, y)) return
        list.findViewById<DashboardModeGroup>(R.id.outbound_modes)?.finishPreviousPress()
        durationScale = Settings.Global.getFloat(list.context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (durationScale <= 0f) return
        target = card
        previousAnimator = card.stateListAnimator
        if (previousAnimator != null) card.stateListAnimator = null
        start = SystemClock.uptimeMillis()
        // Give even DOWN + UP in one display frame a visible start.
        from = minOf(0.993f, card.scaleX)
        applyScale(card, from)
        list.postOnAnimation(this)
    }

    fun observe(event: MotionEvent) {
        if (target == null) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset()
            MotionEvent.ACTION_UP -> {
                release = maxOf(SystemClock.uptimeMillis(), start + (82 * durationScale).toLong())
                list.removeCallbacks(this)
                list.postOnAnimation(this)
            }
            // RecyclerView will cancel its child on interception. The list still sees
            // the original MOVE stream, so hold the same card until the real UP.
        }
    }

    private fun motionEnabled() = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    private fun applyScale(card: View, value: Float) {
        card.scaleX = value
        card.scaleY = value
    }

    override fun run() {
        val card = target ?: return
        if (!motionEnabled() || !card.isShown || !list.pageSelected) return reset()
        val now = SystemClock.uptimeMillis()
        val down = ((now - start) / (82f * durationScale)).coerceIn(0f, 1f)
        if (release != 0L && now >= release) {
            val t = (now - release) / (1000.0 * durationScale)
            if (t >= 0.304) return reset()
            // Underdamped release from rest, with a small overshoot and no layout work.
            val remaining = exp(-17 * t) * (cos(30 * t) + 17.0 / 30 * sin(30 * t))
            applyScale(card, 1f - 0.025f * remaining.toFloat())
        } else {
            val left = 1f - down
            applyScale(card, 0.975f + (from - 0.975f) * left * left * left)
        }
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
        applyScale(card, 1f)
        previousAnimator?.let { card.stateListAnimator = it }
        previousAnimator = null
    }
}

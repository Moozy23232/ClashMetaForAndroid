package com.github.kr328.clash.design.adapter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * A single bounded slice of the real grid. The rows are never scaled: the
 * leading part of the block travels behind the group's header as it closes.
 */
internal class ProxyUnfold(
    val group: Int,
    val first: Int,
    val count: Int,
    private val columns: Int,
    private val height: Int,
    val clipped: Int,
    val headerTop: Int,
    val headerHeight: Int,
    wasClosed: Boolean,
) {
    private val extent = ((count + columns - 1) / columns) * height - clipped
    var progress = if (wasClosed) 0f else 1f
        private set
    private var speed = 0f
    private var animation: ValueAnimator? = null

    fun hiddenTop(index: Int): Int {
        val hidden = clipped + ((1f - progress) * extent).roundToInt()
        return (hidden - index / columns * height).coerceIn(0, height)
    }

    fun stop() {
        val previous = animation
        animation = null
        previous?.cancel()
    }

    fun move(open: Boolean, render: () -> Unit, settled: () -> Unit) {
        stop()
        val end = if (open) 1f else 0f
        val start = progress - end
        // Analytic critical damping with the 250 ms response used by
        // prism_ui UnfoldMotion. Preserve velocity on a second tap.
        val omega = 25.133f
        val slope = speed + omega * start
        val animator = ValueAnimator.ofFloat(0f, 0.367f)
        animation = animator
        animator.duration = 367L
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener {
            val time = it.animatedValue as Float
            val decay = exp(-omega * time)
            val shift = start + slope * time
            progress = (end + shift * decay).coerceIn(0f, 1f)
            speed = (slope - omega * shift) * decay
            render()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(value: Animator) {
                if (animation !== value) return
                animation = null
                settled()
            }
        })
        animator.start()
    }
}

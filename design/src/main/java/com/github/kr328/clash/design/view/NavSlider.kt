package com.github.kr328.clash.design.view

import android.graphics.Paint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import kotlin.math.abs

/** A single indicator shared by taps, page changes and direct manipulation.
 * The page remains selected until release, including across RTL layouts. */
internal class NavSlider(
    private val row: View,
    private val indicator: View,
    private val items: List<View>,
    private val haptic: (Int) -> Boolean = row::performHapticFeedback,
    private val select: (Int) -> Unit,
) {
    private val slop = ViewConfiguration.get(row.context).scaledTouchSlop
    private var selected = -1
    private var targetX = Float.NaN
    private var downX = 0f
    private var downY = 0f
    private var pressed = -1
    private var dragging = false
    private var candidate = -1
    private var pressedIcon: View? = null

    init {
        // Keep a second finger over another icon in this gesture, so POINTER_DOWN
        // cancels the slide instead of dispatching a second independent click.
        (row as? ViewGroup)?.isMotionEventSplittingEnabled = false
        row.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (dragging && (l != oldL || t != oldT || r != oldR || b != oldB)) endPress()
            position(animate = false)
        }
    }

    fun bind(index: Int, icon: View, label: TextView) {
        val item = items[index]
        // A full-width pressed/focus layer looks like a second capsule.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            item.setDefaultFocusHighlightEnabled(false)
        }
        item.setOnFocusChangeListener { _, focused ->
            val flags = label.paintFlags
            label.paintFlags = if (focused) flags or Paint.UNDERLINE_TEXT_FLAG
                else flags and Paint.UNDERLINE_TEXT_FLAG.inv()
        }
        item.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (pressed != -1) return@setOnTouchListener false
                    pressed = index
                    candidate = index
                    downX = event.x
                    downY = event.y
                    pressedIcon = icon
                    // Even a tap shorter than a frame gets a visible release.
                    icon.animate().cancel()
                    icon.scaleX = 0.88f
                    icon.scaleY = 0.88f
                }
                MotionEvent.ACTION_MOVE -> if (pressed == index) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!dragging && abs(dy) > slop && abs(dy) > abs(dx)) {
                        endPress()
                    } else if (dragging || abs(dx) > slop) {
                        if (!dragging) {
                            dragging = true
                            row.parent?.requestDisallowInterceptTouchEvent(true)
                            indicator.animate().cancel()
                            targetX = Float.NaN
                        }
                        move(dx)
                    }
                }
                MotionEvent.ACTION_UP -> if (pressed == index) {
                    val wasDragging = dragging
                    if (wasDragging) move(event.x - downX)
                    val destination = candidate
                    endPress()
                    if (wasDragging) {
                        if (destination != selected) select(destination)
                        position(animate = true)
                    } else if (abs(event.x - downX) <= slop && abs(event.y - downY) <= slop) {
                        view.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel()
            }
            true
        }
    }

    private fun endPress() {
        if (dragging) row.parent?.requestDisallowInterceptTouchEvent(false)
        dragging = false
        pressed = -1
        pressedIcon?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(150)?.start()
        pressedIcon = null
    }

    fun cancel() {
        endPress()
        position(animate = true)
    }

    private fun center(item: View) = row.left + item.left + item.width * 0.5f

    private fun move(dx: Float) {
        val first = center(items.first())
        val last = center(items.last())
        val x = (center(items[pressed]) + dx).coerceIn(minOf(first, last), maxOf(first, last))
        indicator.translationX = x - indicator.width * 0.5f
        val nearest = items.indices.minBy { abs(center(items[it]) - x) }
        if (nearest == candidate) return
        candidate = nearest
        val tick = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
            else HapticFeedbackConstants.CLOCK_TICK
        haptic(tick)
    }

    fun selected(index: Int) {
        if (selected == index) return
        val animate = selected != -1
        endPress()
        selected = index
        position(animate)
    }

    private fun position(animate: Boolean) {
        val item = items.getOrNull(selected) ?: return
        if (item.width == 0 || item.height == 0 || dragging) return
        val x = (row.left + item.left).toFloat()
        val y = (row.top + item.top).toFloat()
        val visible = indicator.visibility == View.VISIBLE
        val sizeChanged = indicator.layoutParams.width != item.width ||
            indicator.layoutParams.height != item.height
        // Do not restart a slide when the bold label requests another layout.
        if (visible && !sizeChanged && targetX == x && indicator.translationY == y) return
        targetX = x
        if (sizeChanged) {
            indicator.layoutParams = indicator.layoutParams.apply {
                width = item.width
                height = item.height
            }
        }
        indicator.animate().cancel()
        indicator.translationY = y
        if (animate && visible) {
            indicator.animate().translationX(x).setDuration(210L)
                .setInterpolator(DecelerateInterpolator()).start()
        } else {
            indicator.translationX = x
        }
        indicator.visibility = View.VISIBLE
    }
}

package com.github.kr328.clash.design.view

import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import kotlin.math.roundToInt

/**
 * Material offsets the entire sheet when collapsed. Keep its full travel distance, but measure
 * the actual content into the visible portion so the fixed search field never sits off screen.
 */
class DashboardPeekHost(
    private val content: DashboardSheet,
    private val behavior: BottomSheetBehavior<*>,
) : ViewGroup(content.context) {
    private var topInset = 0
    private var keyboard = 0
    private var peek = 0
    private var full = 0
    private var visible = 0
    private val slide = object : BottomSheetBehavior.BottomSheetCallback() {
        override fun onSlide(bottomSheet: View, slideOffset: Float) = fit(bottomSheet)
        override fun onStateChanged(bottomSheet: View, newState: Int) = fit(bottomSheet)
    }

    init {
        addView(content, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // Older versions already resize the dialog window via ADJUST_RESIZE.
            val ime = if (Build.VERSION.SDK_INT >= 30)
                (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom - bars.bottom).coerceAtLeast(0) else 0
            if (topInset != bars.top || keyboard != ime) {
                topInset = bars.top
                keyboard = ime
                requestLayout()
            }
            insets
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        behavior.addBottomSheetCallback(slide)
        ViewCompat.requestApplyInsets(this)
    }

    override fun onDetachedFromWindow() {
        behavior.removeBottomSheetCallback(slide)
        super.onDetachedFromWindow()
    }

    private fun heightAt(sheet: View): Int {
        val host = sheet.parent as? View ?: return peek
        return when (behavior.state) {
            BottomSheetBehavior.STATE_EXPANDED -> full
            BottomSheetBehavior.STATE_COLLAPSED -> peek
            else -> (host.height - sheet.top - sheet.paddingTop - sheet.paddingBottom - keyboard)
                .coerceIn(peek, full)
        }
    }

    private fun fit(sheet: View) {
        if (width <= 0 || full <= 0 || isInLayout) return
        val target = heightAt(sheet)
        if (target == visible) return
        visible = target
        content.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY))
        content.layout(0, 0, width, target)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val frame = parent as View
        val padding = frame.paddingTop + frame.paddingBottom
        val limit = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED)
            resources.displayMetrics.heightPixels else MeasureSpec.getSize(heightSpec)
        val available = (limit - topInset - keyboard).coerceAtLeast(0)
        content.measure(widthSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
        full = content.measuredHeight
        // A resized landscape/IME viewport must still fit a header, a node and the search field.
        val half = ((available + frame.paddingTop) * 0.53f).roundToInt() - frame.paddingTop
        val minimum = if (content is GroupQuickSheet) context.dp(278) else context.dp(164)
        peek = minOf(full, maxOf(half, minimum))
        val desired = peek + padding + keyboard
        if (behavior.peekHeight != desired) behavior.peekHeight = desired
        visible = heightAt(frame)
        val width = content.measuredWidth
        if (visible != full) content.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(visible, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, full + keyboard)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        content.layout(0, 0, r - l, visible)
    }
}

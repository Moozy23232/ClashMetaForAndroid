package com.github.kr328.clash.design.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import com.github.kr328.clash.design.R

/** A wrap-content header whose decorative backdrop cannot contribute to its height. */
class HeaderGlassLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Keep the glass layout param at 0dp on every pass. A match_parent View
        // would consume the entire AT_MOST spec before FrameLayout wraps its content.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        findViewById<View>(R.id.header_glass)?.measure(
            MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
        )
    }
}

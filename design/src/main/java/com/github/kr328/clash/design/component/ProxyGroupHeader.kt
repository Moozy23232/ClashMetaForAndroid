package com.github.kr328.clash.design.component

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor

/** Reusable group control: one physical header in the list and one pinned copy. */
class ProxyGroupHeader(context: Context, internal val pinned: Boolean = false) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density + 0.5f).toInt()
    private val fg = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)
    private val inner = context.resolveThemedColor(R.attr.dashNodeSurface)
    private val card = context.resolveThemedColor(R.attr.dashGroupSurface)
    private val feedback = ColorStateList.valueOf(
        (context.resolveThemedColor(R.attr.dashAccent) and 0x00FFFFFF) or 0x1A000000
    )
    private val surface = GradientDrawable().apply { setColor(card) }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun button(drawable: Int, description: Int) = ImageView(context).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(fg)
        contentDescription = context.getString(description)
        background = RippleDrawable(feedback, shape(inner, 999), null)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(14), dp(14), dp(14), dp(14))
        isFocusable = true
        isClickable = true
    }
    private val title = TextView(context).apply {
        setTextColor(fg)
        textSize = 16f
        typeface = TITLE_TYPEFACE
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitle = TextView(context).apply {
        setTextColor(secondary)
        textSize = 12f
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val locate = button(R.drawable.ic_dash_locate, R.string.proxy_locate_selected)
    private val test = button(R.drawable.ic_baseline_flash_on, R.string.delay_test)
    private val expand = button(R.drawable.ic_dash_chevron_right, R.string.proxy_group_expand)
    private val buttons = arrayOf(locate, test, expand)
    private val row = object : LinearLayout(context) {
        private var stacked = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val room = width - paddingLeft - paddingRight
            val controls = buttons.count { it.visibility != GONE } * (dp(48) + dp(4))
            // Keep the usual single row where at least seven full-width title glyphs fit.
            stacked = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY &&
                room - controls < title.textSize * 7
            val selectionWidth = if (stacked) (room - controls).coerceAtLeast(0)
                else LayoutParams.MATCH_PARENT
            if (subtitle.layoutParams.width != selectionWidth) {
                subtitle.layoutParams.width = selectionWidth
                subtitle.minimumHeight = if (stacked) dp(48) else 0
                getChildAt(0).forceLayout()
            }
            if (!stacked) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)

            // Give the title the full first line. The selection and controls share the next.
            val side = MeasureSpec.makeMeasureSpec(dp(48), MeasureSpec.EXACTLY)
            buttons.forEach { if (it.visibility != GONE) it.measure(side, side) }
            getChildAt(0).measure(
                MeasureSpec.makeMeasureSpec(room.coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            val height = paddingTop + title.measuredHeight +
                maxOf(subtitle.measuredHeight, dp(48)) + paddingBottom
            setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (!stacked) return super.onLayout(changed, l, t, r, b)
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val block = getChildAt(0)
            block.layout(paddingLeft, paddingTop, width - paddingRight, paddingTop + block.measuredHeight)
            val mid = paddingTop + title.measuredHeight + maxOf(subtitle.measuredHeight, dp(48)) / 2
            var edge = if (rtl) paddingLeft else width - paddingRight
            for (i in buttons.indices.reversed()) {
                val button = buttons[i]
                if (button.visibility == GONE) continue
                val x = if (rtl) edge else edge - button.measuredWidth
                val y = mid - button.measuredHeight / 2
                button.layout(x, y, x + button.measuredWidth, y + button.measuredHeight)
                edge += (button.measuredWidth + dp(4)) * if (rtl) 1 else -1
            }
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(62)
        setPaddingRelative(dp(14), dp(9), dp(9), dp(9))
        background = RippleDrawable(feedback, surface, null)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(subtitle)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        buttons.forEach {
            addView(it, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        }
        isClickable = true
        isFocusable = true
    }
    init {
        if (pinned) setBackgroundColor(context.resolveThemedColor(R.attr.dashBackground))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(5), dp(5), dp(5), dp(5))
        })
    }

    internal fun turn(progress: Float) {
        expand.rotation = progress * 90f
    }

    fun showActions(locateVisible: Boolean, testVisible: Boolean) {
        locate.visibility = if (locateVisible) VISIBLE else GONE
        test.visibility = if (testVisible) VISIBLE else GONE
    }

    fun bind(name: String, selected: String, collapsed: Boolean, testing: Boolean,
             toggle: () -> Unit, locateSelected: () -> Unit, testGroup: () -> Unit,
             hasRows: Boolean = !collapsed, unfolding: Boolean = false) {
        val radius = dp(23).toFloat()
        val end = if (hasRows && !unfolding) 0f else radius
        surface.cornerRadii = floatArrayOf(radius, radius, radius, radius, end, end, end, end)
        val params = row.layoutParams as LayoutParams
        val margin = if (hasRows) 0 else dp(5)
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            row.layoutParams = params
        }
        title.text = name
        subtitle.text = selected.ifEmpty { "—" }
        turn(if (collapsed) 0f else 1f)
        expand.contentDescription = context.getString(
            if (collapsed) R.string.proxy_group_expand else R.string.proxy_group_collapse
        )
        row.setOnClickListener { toggle() }
        expand.setOnClickListener { toggle() }
        locate.setOnClickListener { locateSelected() }
        test.setOnClickListener { testGroup() }
        test.isEnabled = !testing
        test.alpha = if (testing) 0.45f else 1f
    }

    companion object {
        private val TITLE_TYPEFACE = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}

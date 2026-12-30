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
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitle = TextView(context).apply {
        setTextColor(secondary)
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val locate = button(R.drawable.ic_dash_locate, R.string.proxy_locate_selected)
    private val test = button(R.drawable.ic_baseline_flash_on, R.string.delay_test)
    private val expand = button(R.drawable.ic_dash_chevron_right, R.string.proxy_group_expand)
    private val row = LinearLayout(context).apply {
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
        listOf(locate, test, expand).forEach {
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
}

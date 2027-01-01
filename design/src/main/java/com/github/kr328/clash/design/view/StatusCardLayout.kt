package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlin.math.ceil

/** Layout depends on window, text scale, locale and enabled fields, never on the live values. */
class StatusCardLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private fun <T : View> child(id: Int) = checkNotNull(findViewById<T>(id))
    private val content by lazy { child<LinearLayout>(R.id.status_content) }
    private val heading by lazy { child<LinearLayout>(R.id.status_heading) }
    private val label by lazy { child<TextView>(R.id.status_label) }
    private val status by lazy { child<TextView>(R.id.service_status) }
    private val power by lazy { child<StatusPowerButton>(R.id.power_button) }
    private val exit by lazy { child<View>(R.id.exit_controls) }
    private val flag by lazy { child<View>(R.id.exit_probe_row) }
    private val tags by lazy { child<LinearLayout>(R.id.exit_probe_badges) }
    private val type by lazy { child<TextView>(R.id.exit_probe_type) }
    private val quality by lazy { child<TextView>(R.id.exit_probe_quality) }
    private val metrics by lazy { child<LinearLayout>(R.id.status_metrics) }
    private val uptime by lazy { child<View>(R.id.uptime_column) }
    private val org by lazy { child<View>(R.id.org_column) }
    private val timer by lazy { child<TextView>(R.id.running_duration) }
    private val clockWidth by lazy { timer.widthOf("999:59:59") + context.dp(2) }
    private val headingWidth by lazy {
        label.widthOf(context.getString(R.string.dash_status)) + context.dp(8) +
            maxOf(status.minimumWidth, listOf(R.string.running, R.string.widget_idle, R.string.dash_starting,
                R.string.dash_stopping).maxOf {
                val dot = if (it == R.string.running) context.dp(5) + context.dp(4) else 0
                ceil(status.paint.measureText(context.getString(it))).toInt() + status.paddingLeft +
                    status.paddingRight + dot + 1
            })
    }
    private val tagsWidth by lazy {
        type.widest(R.string.exit_probe_residential, R.string.exit_probe_hosting,
            R.string.exit_probe_mobile, R.string.exit_probe_unknown) + context.dp(4) +
            quality.widest(R.string.exit_probe_quality_good, R.string.exit_probe_quality_normal,
                R.string.exit_probe_quality_risky, R.string.exit_probe_quality_unknown)
    }

    private fun TextView.widthOf(value: String) =
        ceil(paint.measureText(value)).toInt() + compoundPaddingLeft + compoundPaddingRight + 1

    private fun TextView.widest(vararg labels: Int) =
        maxOf(minimumWidth, labels.maxOf { widthOf(context.getString(it)) })

    private val mask = Path()
    internal val motion = DashboardMotion(this)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        motion.attach()
    }

    override fun onDetachedFromWindow() {
        motion.detach()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (isAttachedToWindow) motion.updateVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (isAttachedToWindow) motion.sync()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) motion.sync()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val radius = resources.getDimension(R.dimen.dashboard_corner)
        mask.rewind()
        mask.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (canvas.isHardwareAccelerated) {
            power.drawBackdrop(canvas, height)
            super.dispatchDraw(canvas)
            return
        }
        val save = canvas.save()
        canvas.clipPath(mask)
        power.drawBackdrop(canvas, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        // The nine-lobed power shape overhangs the hit target by 5% on each
        // side. Only the card's own contour clips the artwork.
        clipChildren = false
        clipToPadding = false
        clipToOutline = true
        label.compoundDrawablesRelative[0]?.mutate()?.setTint(context.resolveThemedColor(R.attr.dashTextPrimary))
        // Reserve line boxes before the first result. Fallback fonts on a long organization
        // or localized status must not move the next RecyclerView row.
        for (id in intArrayOf(R.id.service_status, R.id.exit_probe_title, R.id.exit_probe_type,
            R.id.exit_probe_quality, R.id.running_duration, R.id.exit_probe_org)) {
            val field = child<TextView>(id)
            val font = field.paint.fontMetricsInt
            field.layoutParams.height = maxOf(font.bottom - font.top, ceil(field.textSize * 1.32f).toInt()) +
                field.paddingTop + field.paddingBottom
            field.gravity = field.gravity or Gravity.CENTER_VERTICAL
        }
    }

    private fun View.endGap(size: Int) {
        val params = layoutParams as MarginLayoutParams
        params.marginEnd = size
        params.resolveLayoutDirection(layoutDirection)
    }

    private fun View.startGap(size: Int) {
        val params = layoutParams as MarginLayoutParams
        params.marginStart = size
        params.resolveLayoutDirection(layoutDirection)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val space = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val small = space < context.dp(286)
        val button = context.dp(if (small) 84 else 100)
        val badge = context.dp(if (small) 48 else if (space < context.dp(308)) 54 else 60)
        val gap = context.dp(if (space < context.dp(308)) 8 else 10)
        val side = space - button - gap
        val font = resources.configuration.fontScale.coerceAtLeast(1f)
        val below = exit.visibility != GONE && side - badge - gap < context.dp(116) * font
        val width = if (below) space else side
        val stackedHeading = side < headingWidth
        val stackedTags = width - badge - gap < tagsWidth
        val stackedMetrics = width - clockWidth < context.dp(86) * font
        val both = uptime.visibility != GONE && org.visibility != GONE

        (power.layoutParams as LayoutParams).apply {
            this.width = button
            height = button
            gravity = Gravity.END or if (below) Gravity.TOP else Gravity.CENTER_VERTICAL
        }
        content.endGap(if (below) 0 else button + gap)
        heading.endGap(if (below) button + gap else 0)
        heading.orientation = if (stackedHeading) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        heading.minimumHeight = if (below) button else 0
        status.startGap(if (stackedHeading) 0 else context.dp(8))
        (status.layoutParams as MarginLayoutParams).topMargin = if (stackedHeading) context.dp(4) else 0
        flag.endGap(gap)
        flag.layoutParams.width = badge
        flag.layoutParams.height = badge
        tags.orientation = if (stackedTags) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        quality.startGap(if (stackedTags) 0 else context.dp(4))
        (quality.layoutParams as MarginLayoutParams).topMargin = if (stackedTags) context.dp(3) else 0
        metrics.orientation = if (stackedMetrics) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        uptime.layoutParams.width = if (stackedMetrics || !both) LayoutParams.MATCH_PARENT else clockWidth
        org.startGap(if (!stackedMetrics && both) context.dp(if (small) 12 else 24) else 0)
        (org.layoutParams as MarginLayoutParams).topMargin = if (stackedMetrics && both) context.dp(8) else 0
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.text.Layout
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import kotlin.math.ceil
import kotlin.math.roundToInt

private fun TextView.widthFor(value: CharSequence) = ceil(Layout.getDesiredWidth(value, paint)).toInt()

/** Choose the orientation before measuring, independent of the latest one-second sample. */
class DashboardSpeedCard(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private lateinit var pair: LinearLayout
    private lateinit var summary: TextView
    private var summaryWidth = 0
    private var minimumPairWidth = 0

    override fun onFinishInflate() {
        super.onFinishInflate()
        pair = checkNotNull(findViewById<LinearLayout>(R.id.speed_tiles))
        summary = checkNotNull(findViewById<TextView>(R.id.speed_summary))
        val heading = getChildAt(0) as LinearLayout
        val title = heading.getChildAt(1) as TextView
        summaryWidth = context.dp(40) + title.widthFor(title.text) +
            summary.widthFor(context.getString(R.string.format_traffic_forwarded, "8888 MiB"))
        val tileWidth = maxOf((pair.getChildAt(0) as DashboardSpeedTile).minimumTileWidth,
            (pair.getChildAt(1) as DashboardSpeedTile).minimumTileWidth)
        minimumPairWidth = tileWidth * 2 + context.dp(10)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val stacked = width < minimumPairWidth
        val orientation = if (stacked) VERTICAL else HORIZONTAL
        if (pair.orientation != orientation) {
            pair.orientation = orientation
            for (i in 0..1) {
                val params = pair.getChildAt(i).layoutParams as LayoutParams
                params.width = if (stacked) MATCH_PARENT else 0
                params.weight = if (stacked) 0f else 1f
                params.marginStart = if (!stacked && i == 1) context.dp(5) else 0
                params.marginEnd = if (!stacked && i == 0) context.dp(5) else 0
                params.topMargin = if (stacked && i == 1) context.dp(10) else 0
                params.resolveLayoutDirection(pair.layoutDirection)
            }
        }
        summary.visibility = if (width >= summaryWidth) VISIBLE else GONE
        super.onMeasure(widthSpec, heightSpec)
    }
}

/** Size from text first. The chart fills the area below the title without adding its own height. */
class DashboardSpeedTile(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val clip = Path()
    private lateinit var chart: View
    private lateinit var title: View
    private lateinit var number: TextView
    private var fixedWidth = 0
    private var maxDigitsWidth = 0
    private var fullSize = 0f
    internal var minimumTileWidth = 0
        private set

    override fun onFinishInflate() {
        super.onFinishInflate()
        chart = getChildAt(0)
        val content = getChildAt(1) as LinearLayout
        val label = content.getChildAt(0) as LinearLayout
        title = label
        val direction = label.getChildAt(1) as TextView
        val figures = content.getChildAt(1) as LinearLayout
        number = figures.getChildAt(0) as TextView
        val unit = figures.getChildAt(1) as TextView
        val total = content.getChildAt(2) as TextView
        val padding = content.paddingLeft + content.paddingRight
        fullSize = number.textSize
        // compactTrafficParts emits at most four digits, including 1024 after rounding.
        maxDigitsWidth = maxOf(number.widthFor("8888"), number.widthFor("88.8"))
        fixedWidth = padding + context.dp(6) + unit.widthFor("MiB/s")
        minimumTileWidth = maxOf(
            padding + context.dp(22) + direction.widthFor(direction.text),
            padding + total.widthFor(context.getString(R.string.dash_format_cumulative, "8888 MiB")),
            fixedWidth + ceil(maxDigitsWidth * 0.72f).toInt(),
        )
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val ratio = (width - fixedWidth).toFloat() / maxDigitsWidth.coerceAtLeast(1)
        val size = fullSize * ratio.coerceIn(0.72f, 1f)
        if (number.textSize != size) number.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        val preferred = (width / 1.45f).roundToInt()
        if (minimumHeight != preferred) minimumHeight = preferred
        super.onMeasure(widthSpec, heightSpec)
        val chartTop = (title.parent as View).paddingTop + title.measuredHeight + context.dp(4)
        chart.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((measuredHeight - chartTop).coerceAtLeast(0), MeasureSpec.EXACTLY))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val radius = context.dp(22).toFloat()
        clip.rewind()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun dispatchDraw(canvas: Canvas) {
        // RenderNode clips the hardware path to the existing outline. Software canvases don't.
        if (canvas.isHardwareAccelerated) return super.dispatchDraw(canvas)
        val restore = canvas.save()
        canvas.clipPath(clip)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(restore)
    }
}

/** Allow long date and subscription pairs to break as whole fields, never word by word. */
class DashboardFields(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val first = getChildAt(0) as TextView
        val second = getChildAt(1) as TextView
        val both = first.visibility != GONE && second.visibility != GONE
        val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val stacked = both && first.widthFor(first.text) + second.widthFor(second.text) + context.dp(8) > width
        orientation = if (stacked) VERTICAL else HORIZONTAL
        (first.layoutParams as LayoutParams).apply {
            this.width = if (stacked) MATCH_PARENT else 0
            weight = if (stacked) 0f else 1f
        }
        (second.layoutParams as LayoutParams).apply {
            this.width = if (stacked) MATCH_PARENT else LayoutParams.WRAP_CONTENT
            topMargin = if (stacked) context.dp(4) else 0
            marginStart = if (both && !stacked) context.dp(8) else 0
            resolveLayoutDirection(this@DashboardFields.layoutDirection)
        }
        super.onMeasure(widthSpec, heightSpec)
    }
}

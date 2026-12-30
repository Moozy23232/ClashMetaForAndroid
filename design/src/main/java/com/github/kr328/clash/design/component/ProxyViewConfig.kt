package com.github.kr328.clash.design.component

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.getPixels
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.resolveThemedResourceId

class ProxyViewConfig(val context: Context, var proxyLine: Int, nested: Boolean = true) {
    /** Keep the saved column preference. Allow a wider cell for large accessibility text. */
    fun spanSize(contentWidth: Int): Int {
        val preferred = proxyLine.coerceIn(1, 3)
        if (contentWidth <= 0) return 6 / preferred
        val scale = context.resources.configuration.fontScale.coerceAtLeast(1f)
        val minimum = 90f * context.resources.displayMetrics.density * scale
        return 6 / (contentWidth / minimum).toInt().coerceIn(1, preferred)
    }

    val groupSurface = context.resolveThemedColor(R.attr.dashGroupSurface)

    val clickableBackground =
        context.resolveThemedResourceId(android.R.attr.selectableItemBackground)

    val selectedControl = context.resolveThemedColor(R.attr.dashOnAccentColor)
    val selectedBackground = context.resolveThemedColor(R.attr.dashAccent)

    val unselectedControl = context.resolveThemedColor(R.attr.dashTextPrimary)
    val unselectedSubtitle = context.resolveThemedColor(R.attr.dashTextSecondary)
    val delayGood = context.resolveThemedColor(R.attr.dashDelayGood)
    val delayWarn = context.resolveThemedColor(R.attr.dashDelayWarn)
    val delayBad = context.resolveThemedColor(R.attr.dashDelayBad)
    val unselectedBackground = if (nested) context.resolveThemedColor(R.attr.dashNodeSurface) else groupSurface

    val layoutPadding = context.getPixels(R.dimen.proxy_layout_padding).toFloat()
    private val grid2ContentPadding = context.getPixels(R.dimen.proxy_content_padding).toFloat()
    private val grid3ContentPadding = context.getPixels(R.dimen.proxy_content_padding_grid3).toFloat()
    private val grid2TextMargin = context.getPixels(R.dimen.proxy_text_margin).toFloat()
    private val grid3TextMargin = context.getPixels(R.dimen.proxy_text_margin_grid3).toFloat()
    private val grid2TextSize = context.getPixels(R.dimen.proxy_text_size).toFloat()
    private val grid3TextSize = context.getPixels(R.dimen.proxy_text_size_grid3).toFloat()
    private val grid2SubtitleTextSize = context.getPixels(R.dimen.proxy_subtitle_text_size).toFloat()
    private val grid3SubtitleTextSize = context.getPixels(R.dimen.proxy_subtitle_text_size_grid3).toFloat()
    private val grid2DelayTextSize = context.getPixels(R.dimen.proxy_delay_text_size).toFloat()
    private val grid3DelayTextSize = context.getPixels(R.dimen.proxy_delay_text_size_grid3).toFloat()

    val contentPadding get() = if (proxyLine != 3) grid2ContentPadding else grid3ContentPadding
    val textMargin get() = if (proxyLine != 3) grid2TextMargin else grid3TextMargin
    val textSize get() = if (proxyLine != 3) grid2TextSize else grid3TextSize
    val subtitleTextSize get() = if (proxyLine != 3) grid2SubtitleTextSize else grid3SubtitleTextSize
    val delayTextSize get() = if (proxyLine != 3) grid2DelayTextSize else grid3DelayTextSize

    // Both the grid and its unfolding window need the exact same natural row
    // extent. Cache these font metrics for the three supported column settings.
    private val rowHeights = IntArray(3)
    internal val rowHeight: Int
        get() {
            val slot = proxyLine.coerceIn(1, 3) - 1
            if (rowHeights[slot] == 0) {
                val density = context.resources.displayMetrics.density
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.textSize = textSize
                val title = paint.descent() - paint.ascent()
                paint.textSize = subtitleTextSize
                val subtitle = paint.descent() - paint.ascent()
                paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                paint.textSize = delayTextSize
                val latency = maxOf(22f * density, paint.descent() - paint.ascent())
                val gap = (if (proxyLine == 1) 2f else 6f) * density
                val padding = (if (proxyLine == 1) 6f else 10f) * density
                rowHeights[slot] = (layoutPadding * 2 + padding * 2 + title + gap + maxOf(subtitle, latency)).toInt()
            }
            return rowHeights[slot]
        }

    val cardRadius = context.getPixels(R.dimen.proxy_card_radius).toFloat()
}

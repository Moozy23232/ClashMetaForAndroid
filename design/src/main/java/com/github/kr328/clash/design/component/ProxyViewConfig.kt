package com.github.kr328.clash.design.component

import android.content.Context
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

    val cardRadius = context.getPixels(R.dimen.proxy_card_radius).toFloat()
}

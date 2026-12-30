package com.github.kr328.clash.design.component

import android.content.Context
import android.graphics.Color
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.getPixels
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.resolveThemedResourceId

class ProxyViewConfig(val context: Context, var proxyLine: Int) {
    private val colorSurface = context.resolveThemedColor(R.attr.dashCard)

    val clickableBackground =
        context.resolveThemedResourceId(android.R.attr.selectableItemBackground)

    val selectedControl = context.resolveThemedColor(R.attr.dashOnAccentColor)
    val selectedBackground = context.resolveThemedColor(R.attr.dashAccent)

    val unselectedControl = context.resolveThemedColor(R.attr.dashTextPrimary)
    val unselectedSubtitle = context.resolveThemedColor(R.attr.dashTextSecondary)
    val cardStroke = context.resolveThemedColor(R.attr.dashCardStroke)
    val delayGood = context.resolveThemedColor(R.attr.dashDelayGood)
    val delayWarn = context.resolveThemedColor(R.attr.dashDelayWarn)
    val delayBad = context.resolveThemedColor(R.attr.dashDelayBad)
    val unselectedBackground: Int
        get() = if (proxyLine==1) Color.TRANSPARENT else colorSurface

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

    val contentPadding get() = if (proxyLine == 2) grid2ContentPadding else grid3ContentPadding
    val textMargin get() = if (proxyLine == 2) grid2TextMargin else grid3TextMargin
    val textSize get() = if (proxyLine == 2) grid2TextSize else grid3TextSize
    val subtitleTextSize get() = if (proxyLine == 2) grid2SubtitleTextSize else grid3SubtitleTextSize
    val delayTextSize get() = if (proxyLine == 2) grid2DelayTextSize else grid3DelayTextSize

    val cardRadius = context.getPixels(R.dimen.proxy_card_radius).toFloat()
}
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
    val contentPadding
        get() = if (proxyLine==2) context.getPixels(R.dimen.proxy_content_padding).toFloat() else context.getPixels(R.dimen.proxy_content_padding_grid3).toFloat()
    val textMargin
        get() = if (proxyLine==2) context.getPixels(R.dimen.proxy_text_margin).toFloat() else context.getPixels(R.dimen.proxy_text_margin_grid3).toFloat()
    val textSize
        get() = if (proxyLine==2) context.getPixels(R.dimen.proxy_text_size).toFloat() else context.getPixels(R.dimen.proxy_text_size_grid3).toFloat()
    val subtitleTextSize
        get() = if (proxyLine==2) context.getPixels(R.dimen.proxy_subtitle_text_size).toFloat() else context.getPixels(R.dimen.proxy_subtitle_text_size_grid3).toFloat()
    val delayTextSize
        get() = if (proxyLine==2) context.getPixels(R.dimen.proxy_delay_text_size).toFloat() else context.getPixels(R.dimen.proxy_delay_text_size_grid3).toFloat()

    val shadow = Color.argb(
        0x15,
        Color.red(Color.DKGRAY),
        Color.green(Color.DKGRAY),
        Color.blue(Color.DKGRAY),
    )

    val cardRadius = context.getPixels(R.dimen.proxy_card_radius).toFloat()
    var cardOffset = context.getPixels(R.dimen.proxy_card_offset).toFloat()
}
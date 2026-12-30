package com.github.kr328.clash.design

import android.content.Context
import android.net.Uri
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.github.kr328.clash.design.preference.PreferenceScreen
import com.github.kr328.clash.design.databinding.DesignSettingsCommonBinding
import com.github.kr328.clash.design.preference.category
import com.github.kr328.clash.design.preference.clickable
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.preference.tips
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root

class HelpDesign(
    context: Context,
    openLink: (Uri) -> Unit,
) : Design<Unit>(context) {
    private val binding = DesignSettingsCommonBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.surface = surface

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)

        val screen = preferenceScreen(context) {
            tips(R.string.tips_help)

            fun PreferenceScreen.link(@StringRes label: Int, @DrawableRes icon: Int, @StringRes url: Int) {
                val destination = Uri.parse(context.getString(url))
                clickable(title = label, icon = icon) {
                    // Show the publisher without wrapping repository paths across several lines.
                    val host = destination.host.orEmpty()
                    val publisher = destination.pathSegments.firstOrNull()
                    summary = if (host == "github.com" && publisher != null) {
                        "$host · $publisher"
                    } else {
                        // Provide line-break opportunities at domain boundaries at large font scales.
                        host.replace(".", ".\u200B")
                    }
                    clicked { openLink(destination) }
                }
            }

            category(R.string.document)
            link(R.string.clash_wiki, R.drawable.ic_outline_article, R.string.clash_wiki_url)
            link(R.string.clash_meta_wiki, R.drawable.ic_dash_profile_doc, R.string.clash_meta_wiki_url)

            category(R.string.sources)
            link(R.string.clash_meta_core, R.drawable.ic_baseline_extension, R.string.clash_meta_core_url)
            link(R.string.clash_meta_for_android, R.drawable.ic_baseline_apps, R.string.meta_github_url)
        }

        binding.content.addView(screen.root)
    }
}

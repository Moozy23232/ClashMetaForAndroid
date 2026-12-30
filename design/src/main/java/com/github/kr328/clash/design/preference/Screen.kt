package com.github.kr328.clash.design.preference

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.getPixels
import com.github.kr328.clash.design.view.SettingsSection
import kotlinx.coroutines.CoroutineScope

interface PreferenceScreen : CoroutineScope {
    val context: Context
    val root: ViewGroup
    fun beginSection(title: View)
    fun append(preference: Preference)
}

fun CoroutineScope.preferenceScreen(
    context: Context,
    configure: PreferenceScreen.() -> Unit
): PreferenceScreen {
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = context.getPixels(R.dimen.section_inset)
        setPaddingRelative(padding, padding, padding, padding * 2)
    }

    val impl = object : PreferenceScreen, CoroutineScope by this {
        override val context: Context
            get() = context
        override val root: ViewGroup
            get() = root

        private var section: SettingsSection? = null

        override fun beginSection(title: View) {
            root.addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            section = null
        }

        override fun append(preference: Preference) {
            if (preference is TipsPreference) {
                root.addView(preference.view, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = context.getPixels(R.dimen.dash_page_padding)
                })
                section = null
                return
            }
            val container = section ?: SettingsSection(context).apply {
                val spacing = context.getPixels(R.dimen.section_inset)
                root.addView(this, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = spacing
                })
                section = this
            }
            container.addView(preference.view, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    impl.configure()

    return impl
}

fun PreferenceScreen.addElement(preference: Preference) {
    append(preference)
}

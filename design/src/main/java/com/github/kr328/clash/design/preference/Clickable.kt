package com.github.kr328.clash.design.preference

import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.github.kr328.clash.common.compat.getDrawableCompat
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.databinding.PreferenceClickableBinding
import com.github.kr328.clash.design.util.layoutInflater

interface ClickablePreference : Preference {
    var title: CharSequence

    var icon: Drawable?
    var summary: CharSequence?

    fun clicked(clicked: () -> Unit)
}

fun PreferenceScreen.clickable(
    @StringRes title: Int,
    @DrawableRes icon: Int? = null,
    @StringRes summary: Int? = null,
    configure: ClickablePreference.() -> Unit = {}
): ClickablePreference {
    val binding = PreferenceClickableBinding
        .inflate(context.layoutInflater, root, false)

    if (editsSnapshot) binding.arrangeField(action = summary != null)

    val impl = object : ClickablePreference {
        override var icon: Drawable?
            get() = binding.iconView.background
            set(value) {
                binding.iconView.background = value
                binding.iconView.visibility = if (value == null) View.GONE else View.VISIBLE
            }
        override var title: CharSequence
            get() = binding.titleView.text
            set(value) {
                binding.titleView.text = value
            }
        override var summary: CharSequence?
            get() = binding.summaryView.text
            set(value) {
                binding.summaryView.text = value
                binding.summaryView.visibility = if (value == null) View.GONE else View.VISIBLE
            }
        override val view: View
            get() = binding.root

        override fun clicked(clicked: () -> Unit) {
            binding.root.setOnClickListener {
                if (enabled) clicked()
            }
            binding.root.isClickable = enabled
        }
    }

    impl.title = context.getText(title)

    impl.icon = icon?.let { context.getDrawableCompat(it) }

    if (summary != null) {
        impl.summary = context.getText(summary)
    } else {
        impl.summary = null
    }

    impl.configure()

    addElement(impl)

    return impl
}

/** Short values sit across from the field label. On a narrow or large-type
 * screen the existing two-line layout gives both labels the full column. */
private fun PreferenceClickableBinding.arrangeField(action: Boolean) {
    val config = root.resources.configuration
    summaryView.alpha = 0.76f
    summaryView.maxLines = 2
    summaryView.ellipsize = TextUtils.TruncateAt.END
    if (config.screenWidthDp < 320 * config.fontScale) return
    val container = titleView.parent as LinearLayout
    container.orientation = LinearLayout.HORIZONTAL
    container.gravity = Gravity.CENTER_VERTICAL
    titleView.layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    // A short, fixed action label leaves the rest for the full item name.
    val trailing = if (action) LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    summaryView.layoutParams = trailing.apply {
        marginStart = root.resources.getDimensionPixelSize(R.dimen.section_title_gap)
    }
    summaryView.textAlignment = View.TEXT_ALIGNMENT_VIEW_END
}

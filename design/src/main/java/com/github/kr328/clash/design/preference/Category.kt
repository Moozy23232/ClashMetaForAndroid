package com.github.kr328.clash.design.preference

import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.view.OneShotPreDrawListener
import com.github.kr328.clash.design.databinding.PreferenceCategoryBinding
import com.github.kr328.clash.design.util.layoutInflater

fun PreferenceScreen.category(
    @StringRes text: Int,
    focusIn: ScrollView? = null,
) {
    val binding = PreferenceCategoryBinding
        .inflate(context.layoutInflater, root, false)

    binding.textView.text = context.getString(text)

    beginSection(binding.root)
    if (focusIn != null) {
        // The preference column already starts below the inset toolbar.
        OneShotPreDrawListener.add(focusIn) { focusIn.scrollTo(0, binding.root.top) }
    }
}

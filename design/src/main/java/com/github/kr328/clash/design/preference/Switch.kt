package com.github.kr328.clash.design.preference

import android.graphics.drawable.Drawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.github.kr328.clash.common.compat.getDrawableCompat
import com.github.kr328.clash.design.databinding.PreferenceSwitchBinding
import com.github.kr328.clash.design.util.layoutInflater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.reflect.KMutableProperty0

interface SwitchPreference : Preference {
    var icon: Drawable?
    var title: CharSequence?
    var summary: CharSequence?
    var listener: OnChangedListener?
}

fun PreferenceScreen.switch(
    value: KMutableProperty0<Boolean>,
    @DrawableRes icon: Int? = null,
    @StringRes title: Int? = null,
    @StringRes summary: Int? = null,
    onChecked: (Boolean) -> Unit = {},
    onCommitted: (Boolean) -> Unit = {},
    configure: SwitchPreference.() -> Unit = {},
): SwitchPreference {
    val binding = PreferenceSwitchBinding
        .inflate(context.layoutInflater, root, false)

    val impl = object : SwitchPreference {
        override val view: View
            get() = binding.root
        override var icon: Drawable?
            get() = binding.iconView.background
            set(value) {
                binding.iconView.background = value
                binding.iconView.visibility = if (value == null) View.GONE else View.VISIBLE
            }
        override var title: CharSequence?
            get() = binding.titleView.text
            set(value) {
                binding.titleView.text = value
            }
        override var summary: CharSequence?
            get() = binding.summaryView.text
            set(value) {
                binding.summaryView.text = value
                binding.summaryView.visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        override var listener: OnChangedListener? = null
    }

    impl.icon = icon?.let { context.getDrawableCompat(it) }

    if (title != null) {
        impl.title = context.getString(title)
    }

    impl.summary = summary?.let(context::getString)

    impl.configure()

    addElement(impl)

    // Expose one action with the row's text and checked state, including on a keyboard.
    binding.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    binding.switchView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    binding.titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    binding.summaryView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    binding.root.setAccessibilityDelegate(object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Switch::class.java.name
            info.text = listOfNotNull(impl.title, impl.summary).joinToString("\n")
            info.isCheckable = true
            info.isChecked = binding.switchView.isChecked
        }
    })

    launch(Dispatchers.Main) {
        val initial = withContext(Dispatchers.IO) { value.get() }
        binding.switchView.isChecked = initial
        onChecked(initial)

        // Capture on the UI thread and persist in tap order, even across slow IPC writes.
        val writes = Mutex()
        binding.root.setOnClickListener {
            if (!impl.enabled) return@setOnClickListener
            val next = !binding.switchView.isChecked
            binding.switchView.isChecked = next
            onChecked(next)
            this@switch.launch(Dispatchers.Main.immediate) {
                writes.withLock {
                    withContext(Dispatchers.IO) { value.set(next) }
                    // Deliver the persisted tap, never an initial bind or a second property read.
                    onCommitted(next)
                    impl.listener?.onChanged()
                }
            }
        }
        binding.root.isClickable = impl.enabled
    }

    return impl
}

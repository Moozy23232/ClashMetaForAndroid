package com.github.kr328.clash.design.view

import android.content.Context
import android.net.Uri
import android.os.Build
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.Validator
import com.github.kr328.clash.design.util.ValidatorAgeSecretKey
import com.github.kr328.clash.design.util.ValidatorAutoUpdateInterval
import com.github.kr328.clash.design.util.ValidatorHttpUrl
import com.github.kr328.clash.design.util.ValidatorNotBlank
import com.github.kr328.clash.design.util.getHtml
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.service.model.Profile
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.concurrent.TimeUnit

/** Keeps unconfirmed text in the view. Only an immutable, validated snapshot crosses to the service. */
class ProfileForm @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val inset = context.dp(16)
    private val line = context.dp(53)
    private val ink = context.resolveThemedColor(R.attr.dashTextPrimary)
    private lateinit var original: Profile
    private val name = Field(R.string.name, R.string.profile_form_required)
    private val source = Field(R.string.url, R.string.profile_form_required, sensitive = true)
    private val secret = Field(R.string.age_secret_key, R.string.profile_form_optional, sensitive = true)
    private val interval = Field(R.string.profile_form_interval, R.string.profile_form_minimum, numeric = true)
    private val fields = listOf(name, source, secret, interval)
    private val auto = SwitchMaterial(context)
    private val updates = SettingsSection(context)
    private val files = row()
    private val autoRow = row()

    internal var validateSecret: Validator = ValidatorAgeSecretKey
    internal var openFiles: () -> Unit = {}

    init {
        orientation = VERTICAL
        setPaddingRelative(inset, paddingTop, inset, paddingBottom)
        addSection(SettingsSection(context).apply {
            addView(name)
            addView(source)
            addView(secret)
        })

        auto.apply {
            isSaveEnabled = false
            setText(R.string.auto_update)
            textSize = 17f
            setTextColor(ink)
            switchPadding = context.dp(12)
            minimumHeight = line
            setOnCheckedChangeListener { _, on ->
                interval.visibility = if (on) VISIBLE else GONE
                interval.clearError()
                secret.input.imeOptions = secret.options(on)
            }
        }
        autoRow.addView(auto, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        updates.addView(autoRow)
        updates.addView(interval)
        addSection(updates)
        files.apply {
            isFocusable = true
            setBackgroundResource(R.drawable.bg_dash_tools_ripple)
            setOnClickListener { openFiles() }
            addView(context.glyph(R.drawable.ic_outline_folder),
                LayoutParams(context.dp(24), context.dp(24)).apply { marginEnd = inset })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(0, context.dp(10), 0, context.dp(10))
                addView(context.widgetText(17).apply {
                    setTextColor(ink)
                    id = R.id.title_view
                    setText(R.string.browse_files)
                })
                addView(context.widgetText(15).apply { setText(R.string.browse_configuration_providers) })
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_settings_next)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(context.dp(18), context.dp(18)).apply { marginStart = context.dp(8) })
        }
        addSection(SettingsSection(context).apply { addView(files) })
        addView(context.widgetText(14).apply {
            setPaddingRelative(inset, 0, inset, context.dp(16))
            text = context.getHtml(R.string.tips_properties)
        })
    }

    private fun addSection(section: SettingsSection) {
        addView(section, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = inset })
    }

    private fun row() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = line
        setPaddingRelative(inset, 0, inset, 0)
    }

    internal fun bind(profile: Profile) {
        original = profile
        name.value = profile.name
        source.visibility = if (profile.type == Profile.Type.Url) VISIBLE else GONE
        source.value = if (source.visibility == VISIBLE) profile.source else ""
        secret.value = profile.ageSecretKey.orEmpty()
        updates.visibility = if (profile.type == Profile.Type.File) GONE else VISIBLE
        interval.value = originalMinutes()
        auto.isChecked = profile.interval > 0 && updates.visibility == VISIBLE
        interval.visibility = if (auto.isChecked) VISIBLE else GONE
        secret.input.imeOptions = secret.options(auto.isChecked)
        for (field in fields) {
            field.clearError()
            field.mask()
        }
    }

    private fun originalMinutes() = if (original.interval > 0)
        TimeUnit.MILLISECONDS.toMinutes(original.interval).toString() else ""

    private val updateChanged: Boolean
        get() = original.type != Profile.Type.File && (auto.isChecked != (original.interval > 0) ||
            (auto.isChecked && interval.value != originalMinutes()))

    internal val dirty: Boolean
        get() = name.value != original.name ||
            (original.type == Profile.Type.Url && source.value != original.source) ||
            secret.value != original.ageSecretKey.orEmpty() || updateChanged

    internal fun read(showErrors: Boolean): Profile? {
        fun fail(field: Field, message: Int): Profile? {
            if (showErrors) field.error(message)
            return null
        }
        val label = name.value
        if (!ValidatorNotBlank(label)) return fail(name, R.string.should_not_be_blank)
        val url = if (original.type == Profile.Type.Url) source.value else original.source
        if (original.type == Profile.Type.Url && (url.isBlank() || (url != original.source &&
                (!ValidatorHttpUrl(url) || url.any(Char::isWhitespace) || Uri.parse(url).host.isNullOrBlank())))) {
            return fail(source, R.string.accept_http_content)
        }
        val key = secret.value
        if (key != original.ageSecretKey.orEmpty() && !validateSecret(key)) {
            return fail(secret, R.string.age_secret_key_error)
        }
        val millis = when {
            !updateChanged -> original.interval
            !auto.isChecked -> 0L
            else -> {
                val minutes = interval.value
                if (minutes.isEmpty() || !ValidatorAutoUpdateInterval(minutes) ||
                    minutes.toLong() > Long.MAX_VALUE / 60_000L) {
                    return fail(interval, R.string.profile_form_minutes)
                }
                TimeUnit.MINUTES.toMillis(minutes.toLong())
            }
        }
        return original.copy(name = label, source = url, interval = millis,
            ageSecretKey = if (key == original.ageSecretKey.orEmpty()) original.ageSecretKey else key.ifEmpty { null })
    }

    internal fun lock(locked: Boolean) {
        auto.isEnabled = !locked
        files.isEnabled = !locked
        fields.forEach {
            it.input.isEnabled = !locked
            it.reveal?.isEnabled = !locked
            it.mask()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) fields.forEach { it.mask() }
    }

    private inner class Field(
        private val title: Int, hintRes: Int, private val sensitive: Boolean = false, numeric: Boolean = false,
    ) : LinearLayout(this@ProfileForm.context) {
        private val label = context.widgetText(17).apply {
            id = R.id.title_view
            setText(title)
            setTextColor(ink)
        }
        private val error = context.widgetText(14).apply {
            setTextColor(context.resolveThemedColor(R.attr.dashDelayBad))
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = GONE
            setPadding(0, 0, 0, context.dp(12))
        }
        private val group = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        private val editor = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(context).apply {
            id = generateViewId()
            isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
            background = null
            minimumHeight = context.dp(48)
            setPadding(0, context.dp(4), 0, context.dp(4))
            setSingleLine()
            inputType = when {
                numeric -> InputType.TYPE_CLASS_NUMBER
                sensitive -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
            imeOptions = options(!numeric)
            textSize = 17f
            setTextColor(ink)
            setHintTextColor(context.resolveThemedColor(R.attr.dashTextSecondary))
            setHint(hintRes)
            doAfterTextChanged { clearError() }
            if (sensitive) setOnFocusChangeListener { _, focused -> if (!focused) mask() }
        }
        val reveal = if (sensitive) ImageButton(context).apply {
            setBackgroundResource(R.drawable.bg_dash_tools_ripple)
            setPadding(context.dp(13), context.dp(13), context.dp(13), context.dp(13))
            setOnClickListener { visibilityOfText(input.transformationMethod != null) }
        } else null

        var value: String
            get() = input.text.toString()
            set(text) { input.setText(text) }

        init {
            orientation = VERTICAL
            setPaddingRelative(inset, 0, inset, 0)
            minimumHeight = line
            gravity = Gravity.CENTER_VERTICAL
            label.labelFor = input.id
            group.addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            editor.addView(input, LayoutParams(0, WRAP_CONTENT, 1f))
            reveal?.let { editor.addView(it, LayoutParams(context.dp(48), context.dp(48))) }
            group.addView(editor, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(group, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(error, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            // Long translated labels and larger font scales get a full-width second line.
            val remaining = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight -
                label.paint.measureText(label.text.toString()) - if (sensitive) context.dp(48) else 0
            val stack = remaining < input.textSize * 7 + inset
            group.orientation = if (stack) VERTICAL else HORIZONTAL
            label.setPaddingRelative(0, if (stack) context.dp(10) else 0, if (stack) 0 else inset, 0)
            (editor.layoutParams as LayoutParams).apply {
                width = if (stack) MATCH_PARENT else 0
                weight = if (stack) 0f else 1f
            }
            input.gravity = (if (stack) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            super.onMeasure(widthSpec, heightSpec)
        }

        fun options(next: Boolean): Int {
            val action = if (next) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
            return if (sensitive) action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI else action
        }

        private fun visibilityOfText(visible: Boolean) {
            val start = input.selectionStart
            val end = input.selectionEnd
            input.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
            if (start >= 0 && end >= 0) input.setSelection(start, end)
            reveal?.apply {
                contentDescription = context.getString(
                    if (visible) R.string.profile_form_hide else R.string.profile_form_show, label.text)
                setImageResource(if (visible) R.drawable.ic_form_hide else R.drawable.ic_form_reveal)
            }
        }

        fun mask() {
            if (sensitive) visibilityOfText(false)
        }

        fun error(message: Int) {
            error.setText(message)
            error.visibility = VISIBLE
            input.requestFocus()
            input.post { input.requestRectangleOnScreen(android.graphics.Rect(0, 0, input.width,
                input.height + error.height + context.dp(16))) }
        }

        fun clearError() {
            error.visibility = GONE
        }
    }
}

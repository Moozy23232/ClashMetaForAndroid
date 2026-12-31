package com.github.kr328.clash.design.view

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyViewConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.github.kr328.clash.design.util.resolveThemedColor

class ProxySearchBar(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val input = EditText(context)
    private val close = action(R.drawable.ic_baseline_arrow_back, R.string.close)
    private val clear = action(R.drawable.ic_baseline_close, R.string.proxy_clear_search)
    private val locate = action(R.drawable.ic_dash_locate, R.string.proxy_locate_selected)
    private val keyboard get() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun action(icon: Int, label: Int) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(label)
        setBackgroundResource(R.drawable.bg_dash_ripple_circle)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
        setColorFilter(context.resolveThemedColor(R.attr.dashTextPrimary))
        setPadding(12.dp, 12.dp, 12.dp, 12.dp)
        layoutParams = LayoutParams(48.dp, 48.dp)
    }

    private val Int.dp get() = context.dp(this)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(6.dp, 0, 6.dp, 0)
        minimumHeight = 56.dp
        addView(close)
        input.apply {
            hint = context.getString(R.string.sheet_nodes)
            setHintTextColor(context.resolveThemedColor(R.attr.dashTextSecondary))
            setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
            setBackgroundResource(R.drawable.bg_dash_toolbar_button)
            setPaddingRelative(14.dp, 4.dp, 14.dp, 4.dp)
            setSingleLine(true)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textSize = 16f
            minimumHeight = 48.dp
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(160))
            isSaveEnabled = false
            setOnEditorActionListener { _, _, _ ->
                keyboard.hideSoftInputFromWindow(windowToken, 0)
                true
            }
        }
        addView(input, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        clear.visibility = GONE
        clear.setOnClickListener { input.setText("") }
        addView(clear)
        addView(locate)
        close.setOnClickListener { dismiss() }
        visibility = GONE
    }

    internal fun attach(
        root: View, scope: CoroutineScope, config: ProxyViewConfig, count: Int,
        grouped: Boolean, offline: Boolean, originalGroup: () -> Int,
        locateOriginal: (Int, String) -> Boolean,
        select: (Int, String) -> Unit, test: (Int, String) -> Unit,
        restoreSticky: () -> Unit, updateButtons: () -> Unit,
        worker: CoroutineDispatcher = Dispatchers.Default,
    ) {
        fun view(id: Int) = checkNotNull(root.findViewById<View>(id))
        val results = view(R.id.search_results) as ProxySearchResults
        val toolbar = view(R.id.proxy_toolbar)
        val header = view(R.id.header_layout)
        fun locate() {
            val located = if (results.visibility == VISIBLE) results.locate() else {
                val index = originalGroup()
                results.selected(index)?.let { locateOriginal(index, it) } == true
            }
            if (!located) Toast.makeText(context, R.string.proxy_selection_missing, Toast.LENGTH_SHORT).show()
        }
        fun guarded(action: (Int, String) -> Unit): (Int, String) -> Unit = { index, name ->
            if (offline) Toast.makeText(context, R.string.dash_requires_running, Toast.LENGTH_SHORT).show()
            else action(index, name)
        }
        results.bind(scope, config, count, grouped, originalGroup, guarded(select), guarded(test), worker) { filtered ->
            val normal = if (filtered) GONE else VISIBLE
            if (grouped) {
                view(R.id.grouped_view).visibility = normal
                if (filtered) view(R.id.sticky_group).visibility = GONE
                else view(R.id.grouped_view).post { restoreSticky() }
            } else {
                view(R.id.group_host).visibility = normal
                view(R.id.group_strip).visibility = normal
            }
            updateButtons()
        }
        view(R.id.header_frame).addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = (bottom - top - header.paddingBottom).coerceAtLeast(0)
            if (results.paddingTop != height)
                results.setPadding(0, height, 0, results.paddingBottom)
        }
        bind(if (grouped || offline) null else ::locate, results::search) { open ->
            toolbar.visibility = if (open) GONE else VISIBLE
            updateButtons()
        }
        view(R.id.open_search).setOnClickListener { open() }
    }

    private fun bind(locateSelected: (() -> Unit)?, query: (String) -> Unit, openChanged: (Boolean) -> Unit) {
        locate.visibility = if (locateSelected == null) GONE else VISIBLE
        locate.setOnClickListener { locateSelected?.invoke() }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
                query(s.toString())
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        changed = openChanged
    }

    private var changed: (Boolean) -> Unit = {}

    fun open() {
        visibility = VISIBLE
        changed(true)
        input.requestFocus()
        input.post {
            if (isAttachedToWindow && isShown && input.hasFocus()) {
                keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }

    fun dismiss(): Boolean {
        if (visibility != VISIBLE) return false
        keyboard.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        input.setText("")
        visibility = GONE
        changed(false)
        return true
    }
}

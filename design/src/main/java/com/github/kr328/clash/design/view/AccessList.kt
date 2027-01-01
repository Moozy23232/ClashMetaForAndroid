package com.github.kr328.clash.design.view

import android.content.Context
import android.os.Parcelable
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.adapter.AppAdapter
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.service.model.AccessControlMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep one adapter throughout search. Only matching package IDs participate in search actions. */
internal class AccessList(
    private val root: View,
    private val scope: CoroutineScope,
    private val selected: MutableSet<String>,
    mode: AccessControlMode,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
) {
    private val context = root.context
    private fun <T : View> view(id: Int) = checkNotNull(root.findViewById<T>(id))
    private val input = view<EditText>(R.id.access_query)
    private val clear = view<ImageButton>(R.id.access_clear)
    private val toggle = view<ImageButton>(R.id.access_apply)
    private val search = view<ImageButton>(R.id.search_view)
    private val menu = view<ImageButton>(R.id.menu_view)
    private val title = view<TextView>(R.id.activity_bar_title_view)
    private val hint = view<TextView>(R.id.access_hint)
    private val count = view<TextView>(R.id.access_count)
    private val empty = view<TextView>(R.id.access_empty)
    private val list = view<RecyclerView>(R.id.recycler_list)
    private val rows = AppAdapter(selected, { ready }, ::updateStatus)
    private val manager = LinearLayoutManager(context)
    private val keyboard get() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private var filter: Job? = null
    private var searching = false
    private var ready = false
    private val usesList = mode != AccessControlMode.AcceptAll
    private var shownCount = -1
    private var clearResults: Boolean? = null
    private var saved: Parcelable? = null
    var apps: List<AppInfo> = emptyList()
        private set

    init {
        input.configureSingleLineStartAligned()
        list.itemAnimator = null
        list.layoutManager = manager
        list.adapter = rows
        view<TextView>(R.id.access_mode).setText(when (mode) {
            AccessControlMode.AcceptAll -> R.string.access_mode_all
            AccessControlMode.AcceptSelected -> R.string.access_mode_allow
            AccessControlMode.DenySelected -> R.string.access_mode_deny
        })
        hint.visibility = if (usesList) View.GONE else View.VISIBLE
        search.setOnClickListener {
            saved = manager.onSaveInstanceState()
            showSearch(true)
            input.requestFocus()
            input.post {
                if (searching && input.hasFocus()) keyboard.showSoftInput(input, 0)
            }
        }
        clear.setOnClickListener { input.setText("") }
        input.setOnEditorActionListener { _, _, _ ->
            keyboard.hideSoftInputFromWindow(input.windowToken, 0)
            true
        }
        input.doAfterTextChanged { if (searching) applyQuery() }
        toggle.setOnClickListener {
            if (searching && ready && rows.apps.isNotEmpty()) {
                val remove = rows.apps.all { it.packageName in selected }
                for (app in rows.apps) {
                    if (remove) selected.remove(app.packageName) else selected.add(app.packageName)
                }
                refreshSelection()
            }
        }
        updateStatus()
    }

    fun submit(value: List<AppInfo>) {
        apps = value
        saved = null
        applyQuery()
    }

    fun refreshSelection() {
        rows.refreshSelection()
        updateStatus()
    }

    private fun updateStatus() {
        if (shownCount != selected.size) {
            shownCount = selected.size
            count.text = context.getString(R.string.access_count, shownCount)
        }
        toggle.isEnabled = ready && rows.itemCount > 0
        toggle.alpha = if (toggle.isEnabled) 1f else 0.45f
        if (!searching) return
        val all = toggle.isEnabled && rows.apps.all { it.packageName in selected }
        if (clearResults == all) return
        clearResults = all
        toggle.contentDescription = context.getString(
            if (all) R.string.access_clear_results else R.string.access_select_results
        )
        toggle.setImageResource(if (all) R.drawable.ic_dash_check else R.drawable.ic_outline_check_circle)
    }

    private fun showSearch(show: Boolean) {
        searching = show
        val normal = if (show) View.GONE else View.VISIBLE
        // Keep the mode and count in sight when the keyboard takes most of the window.
        if (!usesList) hint.visibility = normal
        menu.visibility = normal
        search.visibility = normal
        title.visibility = normal
        input.visibility = if (show) View.VISIBLE else View.GONE
        toggle.visibility = input.visibility
        clear.visibility = View.GONE
        updateStatus()
    }

    fun dismiss(): Boolean {
        if (!searching) return false
        keyboard.hideSoftInputFromWindow(input.windowToken, 0)
        showSearch(false)
        input.setText("")
        applyQuery()
        saved?.let(manager::onRestoreInstanceState)
        saved = null
        return true
    }

    private fun applyQuery() {
        filter?.cancel()
        val query = input.text.toString().trim()
        clear.visibility = if (searching && input.length() > 0) View.VISIBLE else View.GONE
        val source = apps
        if (query.isEmpty()) {
            display(source)
            return
        }
        ready = false
        updateStatus()
        filter = scope.launch(Dispatchers.Main.immediate) {
            delay(100)
            val matches = withContext(worker) {
                val terms = query.split(Regex("\\s+")).distinct()
                source.filter { app ->
                    terms.all { term ->
                        app.label.contains(term, ignoreCase = true) ||
                            app.packageName.contains(term, ignoreCase = true)
                    }
                }
            }
            display(matches)
        }
    }

    private fun display(items: List<AppInfo>) {
        ready = true
        rows.submit(items)
        if (searching) list.scrollToPosition(0)
        empty.setText(R.string.access_no_matches)
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        updateStatus()
    }
}

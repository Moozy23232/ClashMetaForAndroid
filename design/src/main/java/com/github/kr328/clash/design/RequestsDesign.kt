package com.github.kr328.clash.design

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class ObservedConnection(
    val id: String, val start: Long, val seen: Long, val host: String, val ip: String,
    val port: Int, val network: String, val process: String, val uid: Int,
    val app: String, val icon: Drawable.ConstantState?, val rule: String, val payload: String,
    val path: List<String>, val route: Route, val up: Long, val down: Long,
    val upRate: Long?, val downRate: Long?,
) {
    enum class Route { DIRECT, PROXY, UNKNOWN }

    // DiffUtil asks for this payload on the main thread, also for offscreen rows.
    // Only seen, bytes and rates may change without rebinding the identity and route.
    internal fun sameMetadata(other: ObservedConnection): Boolean =
        id == other.id && start == other.start && host == other.host && ip == other.ip &&
            port == other.port && network == other.network && process == other.process &&
            uid == other.uid && app == other.app && icon == other.icon && rule == other.rule &&
            payload == other.payload && path == other.path && route == other.route

    fun matches(filter: Route?, text: String): Boolean {
        if (filter != null && route != filter) return false
        if (text.isBlank()) return true
        return host.contains(text, true) || ip.contains(text, true) || network.contains(text, true) ||
            app.contains(text, true) || process.contains(text, true) || rule.contains(text, true) ||
            payload.contains(text, true) || route.name.contains(text, true) ||
            (uid > 0 && uid.toString().contains(text, true)) || path.any { it.contains(text, true) }
    }
}

data class RequestScreen(
    val session: String = "",
    val active: List<ObservedConnection> = emptyList(),
    val ended: List<ObservedConnection> = emptyList(),
    val total: Int = 0, val remaining: Long = 0, val frozen: Boolean = false,
    val partial: Boolean = false, val error: Int = 0,
)

class RequestsDesign(context: Context) : Design<RequestsDesign.Action>(context) {
    enum class Action { Record, Stop, Clear }

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
    private val primary = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)
    private val card = context.resolveThemedColor(R.attr.dashCard)
    private val accent = context.resolveThemedColor(R.attr.dashAccentInk)
    private val soft = context.resolveThemedColor(R.attr.dashAccentSoft)
    private val good = context.resolveThemedColor(R.attr.dashDelayGood)
    private val largeType = context.resources.configuration.fontScale >= 1.5f
    private val bg = context.resolveThemedColor(R.attr.dashBackground)
    private val minute = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    private var screen = RequestScreen()
    private var dialog: AlertDialog? = null
    private var filter: ObservedConnection.Route? = null
    private var past = false
    private var newest = true

    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
    }

    private fun ripple(fill: Int, radius: Int) =
        RippleDrawable(ColorStateList.valueOf((primary and 0xffffff) or 0x16000000),
            shape(fill, radius), shape(Color.WHITE, radius))

    private fun row(vertical: Boolean = false) = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    private fun label(size: Int, ink: Int = primary, bold: Boolean = false) = TextView(context).apply {
        textSize = size.toFloat()
        setTextColor(ink)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun tool(key: Int, icon: Int, desc: Int, click: () -> Unit) = ImageButton(context).apply {
        id = key
        contentDescription = context.getString(desc)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        background = ripple(Color.TRANSPARENT, 24)
        setImageResource(icon)
        if (key == R.id.requests_back) drawable.mutate().isAutoMirrored = true
        setColorFilter(primary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(13), dp(13), dp(13), dp(13))
        setOnClickListener { click() }
    }

    private fun pill(key: Int, title: Int, click: () -> Unit) = label(14).apply {
        id = key
        setText(title)
        minHeight = dp(48)
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setPadding(dp(13), dp(4), dp(13), dp(4))
        minWidth = dp(48)
        isFocusable = true
        setOnClickListener { click() }
    }
    private fun TextView.mark(on: Boolean) {
        isSelected = on
        setTextColor(if (on) accent else secondary)
        background = ripple(if (on) soft else Color.TRANSPARENT, 24)
    }

    private val record = pill(R.id.requests_record, R.string.requests_record) {
        if (screen.remaining > 0) requests.trySend(Action.Stop)
        else confirm(R.string.requests_record, R.string.requests_record_prompt, Action.Record)
    }
    private val clear = tool(R.id.requests_clear, R.drawable.ic_baseline_clear_all, R.string.requests_clear) {
        confirm(R.string.requests_clear, R.string.requests_clear_prompt, Action.Clear)
    }
    private val live = pill(R.id.requests_active, R.string.requests_all) { switchList(false) }
    private val ended = pill(R.id.requests_ended, R.string.requests_all) { switchList(true) }
    private val sort = tool(R.id.requests_sort, R.drawable.ic_baseline_swap_vert, R.string.requests_newest) {
        newest = !newest
        updateSort()
        redraw(true)
    }

    private fun updateSort() {
        sort.contentDescription = context.getString(if (newest) R.string.requests_newest else R.string.requests_oldest)
        sort.isSelected = !newest
        sort.setColorFilter(if (newest) secondary else accent)
    }

    private val chips = listOf(
        pill(R.id.requests_all, R.string.requests_all) { select(null) },
        pill(R.id.requests_direct, R.string.requests_direct) { select(ObservedConnection.Route.DIRECT) },
        pill(R.id.requests_proxy, R.string.requests_proxy) { select(ObservedConnection.Route.PROXY) },
        pill(R.id.requests_unknown, R.string.requests_unknown) { select(ObservedConnection.Route.UNKNOWN) },
    )
    private val search = EditText(context).apply {
        id = R.id.requests_search
        hint = context.getString(R.string.requests_search)
        setHintTextColor(secondary)
        setTextColor(primary)
        background = null
        textSize = 15f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        ellipsize = TextUtils.TruncateAt.END
        // Single-line text uses a very wide layout. Keep an empty RTL hint
        // inside the field, and let Android scroll to the caret when editing.
        setHorizontallyScrolling(false)
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        isSaveEnabled = false
        minHeight = dp(48)
        setPaddingRelative(dp(16), dp(6), 0, dp(6))
    }
    private val adapter = Rows()
    private val manager = LinearLayoutManager(context)
    private val list = RecyclerView(context).apply {
        id = R.id.requests_list
        layoutManager = manager
        adapter = this@RequestsDesign.adapter
        itemAnimator = null
        setHasFixedSize(true)
        clipToPadding = false
        setPadding(0, 0, 0, dp(12))
    }
    private fun messageLabel(inset: Int) = label(15, secondary).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        maxLines = 5
        setPadding(inset, dp(8), inset, dp(8))
    }
    private val standalone = messageLabel(dp(12))
    private var windowEdges = Insets.NONE
    private var keyboardOpen = false
    private var compactSearch = false
    private var firstMatch = RecyclerView.NO_POSITION
    private fun atFirstMatch() = firstMatch != RecyclerView.NO_POSITION &&
        list.scrollState == RecyclerView.SCROLL_STATE_IDLE && manager.findViewByPosition(firstMatch)?.top == list.paddingTop

    private val bar = row()
    private val controls = row()
    private val filters = row()
    private val options = row()
    // Reserve four count digits (1,024 history entries) so live updates never
    // flip the number of rows. No text measuring on the refresh path.
    private val filterWidths = chips.map {
        val text = if (it.id == R.id.requests_all) "${it.text} 1024" else it.text
        kotlin.math.ceil(android.text.Layout.getDesiredWidth(text, it.paint)).toInt()
    }
    private val singleRowWidth = chips.indices.sumOf { i ->
        maxOf(dp(48), filterWidths[i] + chips[i].paddingLeft + chips[i].paddingRight)
    }
    private val tabStrip = strip(row().apply {
        addView(live)
        addView(ended)
    })

    override val root: LinearLayout = object : LinearLayout(context) {
        init {
            orientation = VERTICAL
            setBackgroundColor(bg)
            isFocusableInTouchMode = true
            gravity = Gravity.TOP
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // The content fills each ancestor up to the decor. Android can fit a
            // parent during this same dispatch. Subtract its physical padding
            // before measuring the children, without a layout feedback pass.
            var remaining = windowEdges
            var ancestor = parent
            while (ancestor is View && remaining != Insets.NONE) {
                remaining = Insets.subtract(remaining, Insets.of(ancestor.paddingLeft,
                    ancestor.paddingTop, ancestor.paddingRight, ancestor.paddingBottom))
                ancestor = ancestor.parent
            }
            setPadding(remaining.left.coerceAtLeast(0), remaining.top.coerceAtLeast(0),
                remaining.right.coerceAtLeast(0), remaining.bottom.coerceAtLeast(0))
            val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val height = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
            // Keep the field reachable even in a short landscape window with an IME.
            // Decide before measuring, including on legacy adjustResize windows.
            val stack = largeType && width < dp(465) && height >= dp(420)
            val direction = if (stack) VERTICAL else HORIZONTAL
            if (controls.orientation != direction) {
                controls.orientation = direction
                tabStrip.layoutParams = if (stack) LayoutParams(MATCH_PARENT, WRAP_CONTENT) else weight()
                record.layoutParams = LayoutParams(if (stack) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (stack) topMargin = dp(4)
                }
            }
            // Keep the sort target outside both rows. The strip can still scroll if
            // even two labels exceed the available width (e.g. split screen).
            val room = width - filters.paddingLeft - filters.paddingRight - sort.layoutParams.width
            // In a short split window there may be no keyboard to dismiss.
            // Keep the session controls and a scrollable strip in that case.
            val wrap = height >= dp(if (keyboardOpen) 240 else 376) && room < singleRowWidth
            val flow = if (wrap) VERTICAL else HORIZONTAL
            if (options.orientation != flow) {
                options.orientation = flow
                val inset = dp(if (wrap) 8 else 13)
                chips.forEachIndexed { i, chip ->
                    chip.setPadding(inset, chip.paddingTop, inset, chip.paddingBottom)
                    chip.minWidth = if (wrap) {
                        maxOf(dp(48), maxOf(filterWidths[i % 2], filterWidths[i % 2 + 2]) + 2 * inset)
                    } else dp(48)
                }
                for (i in 0 until options.childCount) {
                    options.getChildAt(i).layoutParams = LayoutParams(if (wrap) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT)
                }
            }
            // A short IME viewport must still have room for a target and its route.
            controls.visibility = if (height < dp(if (wrap) 376 else 232)) GONE else VISIBLE
            bar.visibility = if (height < dp(184)) GONE else VISIBLE
            filters.visibility = if (height < dp(132)) GONE else VISIBLE
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    init {
        bar.addView(tool(R.id.requests_back, R.drawable.ic_baseline_arrow_back, R.string.close) {
            (context as? Activity)?.finish()
        })
        bar.addView(label(23, primary, true).apply { setText(R.string.requests_title) }, weight())
        bar.addView(tool(R.id.requests_help, R.drawable.ic_baseline_info, R.string.requests_help) {
            message(context.getString(R.string.requests_help), context.getString(R.string.requests_explain))
        })
        bar.addView(clear)
        root.addView(bar, MATCH_PARENT, WRAP_CONTENT)
        controls.addView(tabStrip, weight())
        controls.addView(record)
        controls.setPaddingRelative(dp(6), dp(4), dp(10), dp(4))
        root.addView(controls, MATCH_PARENT, WRAP_CONTENT)
        for (pair in chips.chunked(2)) {
            options.addView(row().apply {
                pair.forEach { addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f)) }
            }, WRAP_CONTENT, WRAP_CONTENT)
        }
        filters.addView(strip(options).apply { isFillViewport = true }, weight())
        updateSort()
        filters.addView(sort)
        filters.setPaddingRelative(dp(6), 0, dp(4), 0)
        root.addView(filters, MATCH_PARENT, WRAP_CONTENT)
        val pane = FrameLayout(context).apply {
            setPadding(dp(14), 0, dp(14), 0)
            addView(list, MATCH_PARENT, MATCH_PARENT)
            addView(standalone, MATCH_PARENT, MATCH_PARENT)
        }
        root.addView(pane, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        // On Android 10 a posted click may run between a consumed dispatch
        // and the IME insets. Track the last laid-out keyboard viewport.
        list.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (keyboardOpen) {
                val short = bottom - top in 1 until dp(if (largeType) 240 else 128)
                // Opening the keyboard again need not change the query. Only
                // advance from the very top, never from a user's reading position.
                if (short && !compactSearch && search.hasFocus() && search.text.isNotBlank()) {
                    list.post {
                        if (compactSearch && search.hasFocus() && search.text.isNotBlank() &&
                            list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.canScrollVertically(-1)) {
                            anchorMatch(adapter.currentList)
                        }
                    }
                }
                compactSearch = short
            }
        }
        val field = row().apply {
            background = shape(card, 28)
            addView(search, weight())
        }
        val erase = tool(View.NO_ID, R.drawable.ic_baseline_close, R.string.requests_clear_query) { search.text.clear() }
        erase.visibility = View.GONE
        field.addView(erase)
        search.doAfterTextChanged {
            val editing = !it.isNullOrEmpty()
            if (editing != (erase.visibility == View.VISIBLE)) {
                erase.visibility = if (editing) View.VISIBLE else View.GONE
                search.ellipsize = if (editing) null else TextUtils.TruncateAt.END
                search.setHorizontallyScrolling(editing)
                if (!editing) search.scrollTo(0, 0)
            }
            redraw(true)
        }
        root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(14), dp(5), dp(14), dp(10))
        })
        // AppCompat sub-decor may consume the bars before the content view sees
        // them. Use Design's single window dispatch, never add the two sources.
        if (context is AppCompatActivity) {
            surface.onWindowInsets = ::applyWindowInsets
        } else {
            ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                applyWindowInsets(insets)
                insets
            }
        }
        root.doOnAttach { ViewCompat.requestApplyInsets(it) }
        root.requestFocus()
        select(null)
        show(RequestScreen(error = R.string.requests_waiting))
    }

    private fun applyWindowInsets(insets: WindowInsetsCompat) {
        // No window geometry survives consumption. Keep the last layout and
        // keyboard state, but still accept real zero edges in immersive windows.
        if (insets.isConsumed) return
        val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        // Insets are physical window edges. The keyboard overlaps navigation.
        // Before Android 11 the reported system-bar bottom can include the IME.
        val open = ime > insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars()).bottom
        // An empty system-bar dispatch alone is not evidence of keyboard dismissal.
        if (!open && safe != Insets.NONE && firstMatch != RecyclerView.NO_POSITION) {
            // Restore the recording status and minute only if the reader hasn't scrolled.
            if (atFirstMatch()) manager.scrollToPositionWithOffset(0, 0)
            firstMatch = RecyclerView.NO_POSITION
        }
        if (!open && safe != Insets.NONE) compactSearch = false
        keyboardOpen = open
        val next = Insets.of(safe.left, safe.top, safe.right, maxOf(safe.bottom, ime))
        if (windowEdges != next) {
            windowEdges = next
            root.requestLayout()
        }
    }

    private fun strip(content: View) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(12))
        addView(content)
        // A split window can collapse two rows into one horizontal strip.
        // Keep its selection in view on resize, without fighting manual scrolling.
        addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (content.width > width && (r - l != oldR - oldL || b - t != oldB - oldT)) {
                val selected = if (content === options) chips[(filter?.ordinal ?: -1) + 1]
                    else if (past) ended else live
                selected.requestRectangleOnScreen(Rect(0, 0, selected.width, selected.height), true)
            }
        }
    }

    private fun TextView.update(next: String) {
        if (text != next) text = next
    }

    fun show(next: RequestScreen) {
        if (screen.session != next.session) {
            past = false
            dismiss()
        }
        val controlsChanged = record.background == null || (screen.remaining > 0) != (next.remaining > 0) || screen.frozen != next.frozen
        // RequestFeed reuses the exact same closed snapshot until its cursor changes.
        val sameHistory = past && screen.ended === next.ended && screen.error == next.error
        screen = next
        val recording = next.remaining > 0
        val disabled = next.session.isEmpty()
        clear.isEnabled = !disabled
        clear.alpha = if (disabled) 0.4f else 1f
        record.isEnabled = recording || (!disabled && next.error == 0)
        record.alpha = if (record.isEnabled) 1f else 0.5f
        if (controlsChanged) {
            record.setText(if (recording) R.string.requests_end else if (next.frozen) R.string.requests_new else R.string.requests_record)
            record.background = ripple(if (recording) soft else card, 24)
            record.setTextColor(accent)
        }
        live.update(context.getString(if (next.frozen) R.string.requests_snapshot else R.string.requests_active, next.total))
        ended.update(context.getString(R.string.requests_ended, next.ended.size))
        val status = when {
            next.session.isEmpty() -> ""
            next.frozen -> context.getString(R.string.requests_frozen)
            recording -> context.getString(R.string.requests_recording, duration(next.remaining))
            else -> context.getString(R.string.requests_tip)
        }
        adapter.updateStatus(if (next.partial) status + " · " + context.getString(R.string.requests_partial) else status)
        if (!sameHistory) redraw(false)
    }

    private fun select(route: ObservedConnection.Route?) {
        filter = route
        chips.forEachIndexed { i, text -> text.mark(i == (route?.ordinal ?: -1) + 1) }
        redraw(true)
    }
    private fun switchList(ended: Boolean) {
        past = ended
        redraw(true)
    }

    private fun anchorMatch(rows: List<Cell>) {
        firstMatch = rows.indexOfFirst { it.item != null || it.key == "empty" }
        if (firstMatch != RecyclerView.NO_POSITION) manager.scrollToPositionWithOffset(firstMatch, 0)
    }

    private fun redraw(reset: Boolean) {
        if (live.isSelected != !past) live.mark(!past)
        if (ended.isSelected != past || ended.background == null) ended.mark(past)
        val query = search.text.toString().trim()
        val entries = if (past) screen.ended else screen.active
        chips[0].update(context.getString(R.string.requests_all) + " " + entries.size)
        val matches = if (filter == null && query.isEmpty()) entries else entries.filter { it.matches(filter, query) }
        val shown = if (newest) matches else matches.asReversed()
        val visible = mutableListOf<Cell>()
        if (screen.session.isNotEmpty()) visible += Cell("status", "")
        if (screen.error == 0) {
            var last = Long.MIN_VALUE
            for (item in shown) {
                val key = item.start / 60000
                if (key != last) {
                    // A live tick usually leaves each minute heading at the same index.
                    // Reuse the immutable heading only on an exact epoch-minute match.
                    val heading = "t$key"
                    val current = adapter.currentList.getOrNull(visible.size)
                    visible += if (current != null && current.item == null && current.key == heading) current
                    else Cell(heading, minute.format(Date(item.start)))
                    last = key
                }
                visible += Cell(item.id, "", item, past)
            }
        }
        // The recording notice can take most of a short IME viewport at large
        // font scales. Scroll both messages in order instead of overlaying them.
        if (screen.error != 0 || shown.isEmpty()) {
            val message = when {
                screen.error != 0 -> screen.error
                query.isNotEmpty() || filter != null -> R.string.requests_no_match
                past -> R.string.requests_none_ended
                else -> R.string.requests_none
            }
            if (visible.isEmpty()) standalone.update(context.getString(message))
            else visible += Cell("empty", context.getString(message))
        }
        // Only the disconnected (no heading) case owns the whole pane. Hide
        // stale rows immediately, even while their diff is still running.
        standalone.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (visible.isEmpty()) View.INVISIBLE else View.VISIBLE
        val follow = !reset && atFirstMatch()
        val top = reset || follow || (!list.canScrollVertically(-1) && list.scrollState == RecyclerView.SCROLL_STATE_IDLE)
        adapter.submitList(visible) {
            if (top && visible.isNotEmpty() && (!follow || atFirstMatch())) {
                // With a large keyboard the recording status and minute can fill the
                // viewport. Anchor a filtered search on its first match. Both headings
                // stay reachable above it, and clearing the query returns to the top.
                val shortSearch = (reset || follow) && query.isNotEmpty() && search.hasFocus() && compactSearch
                if (shortSearch) anchorMatch(visible) else firstMatch = RecyclerView.NO_POSITION
                if (firstMatch == RecyclerView.NO_POSITION) list.scrollToPosition(0)
            }
        }
    }

    private fun confirm(title: Int, body: Int, action: Action) {
        dismiss()
        val current = screen.session
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title).setMessage(body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(title) { _, _ -> if (screen.session == current) requests.trySend(action) }
            .show()
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun message(title: String, body: String) {
        dismiss()
        dialog = MaterialAlertDialogBuilder(context).setTitle(title).setMessage(body)
            .setPositiveButton(R.string.close, null).show()
    }

    private fun duration(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        val minutes = seconds / 60 % 60
        val remainder = seconds % 60
        return buildString(8) {
            if (seconds >= 3600) append(seconds / 3600).append(':')
            if (minutes < 10) append('0')
            append(minutes).append(':')
            if (remainder < 10) append('0')
            append(remainder)
        }
    }

    private val units = arrayOf("KiB", "MiB", "GiB", "TiB")

    private fun bytes(n: Long): String {
        if (n < 1024) return "$n B"
        var value = n / 1024.0
        var unit = 0
        while (unit < units.lastIndex && value >= 1024) {
            value /= 1024
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }
    private fun rate(row: ObservedConnection, compact: Boolean = false): String {
        val up = row.upRate ?: return "—"
        val down = row.downRate ?: return "—"
        if (!compact) return "↑ ${bytes(up)}/s   ↓ ${bytes(down)}/s"
        // Allow a wrap between directions, not between the value and its unit.
        fun speed(n: Long) = bytes(n).replace(' ', '\u202f') + "/\u2060s"
        return "↑\u202f${speed(up)}  ↓\u202f${speed(down)}"
    }

    private fun owner(row: ObservedConnection) = row.app.ifEmpty {
        if (row.uid > 0) "UID ${row.uid}" else row.process.ifEmpty { context.getString(R.string.requests_incomplete) }
    }

    private fun destination(r: ObservedConnection) = r.host.ifEmpty { r.ip }.ifEmpty { "—" }

    private fun route(r: ObservedConnection): String {
        val node = r.path.firstOrNull()
        return when (r.route) {
            ObservedConnection.Route.DIRECT -> if (node == "DIRECT" || node == null) "DIRECT" else "DIRECT · $node"
            ObservedConnection.Route.PROXY -> node ?: context.getString(R.string.requests_proxy)
            ObservedConnection.Route.UNKNOWN -> listOfNotNull(context.getString(R.string.requests_unknown), node).joinToString(" · ")
        }
    }

    private fun detail(r: ObservedConnection, closed: Boolean) {
        val values = listOf(
            R.string.requests_outbound to route(r),
            R.string.requests_path to r.path.asReversed().joinToString(" → "),
            R.string.requests_rule to r.rule,
            R.string.requests_payload to r.payload,
            R.string.requests_app to owner(r),
            R.string.requests_process to r.process,
            R.string.requests_uid to r.uid.takeIf { it > 0 }?.toString(),
            R.string.requests_domain to r.host,
            R.string.requests_address to r.ip,
            R.string.requests_port to r.port.takeIf { it > 0 }?.toString(),
            R.string.requests_network to r.network,
            R.string.requests_start to stamp.format(Date(r.start)),
            R.string.requests_seen to stamp.format(Date(r.seen)),
            R.string.requests_duration to duration(r.seen - r.start),
            R.string.requests_transfer to "↑ ${bytes(r.up)}   ↓ ${bytes(r.down)}",
            R.string.requests_rate to rate(r),
        )
        val text = values.joinToString("\n\n") { (key, v) ->
            context.getString(key) + "\n" + (v?.takeIf { it.isNotBlank() } ?: "—")
        }
        message(destination(r), if (closed) text + "\n\n" + context.getString(R.string.requests_ended_note) else text)
    }

    private data class Cell(val key: String, val title: String, val item: ObservedConnection? = null, val closed: Boolean = false)

    private class Heading(text: TextView) : RecyclerView.ViewHolder(text)
    private inner class ConnectionHolder(private val container: LinearLayout) : RecyclerView.ViewHolder(container) {
        val icon = ImageView(context)
        val host = label(16, primary, true)
        val time = label(12, secondary).apply { typeface = Typeface.MONOSPACE }
        val chain = label(14).apply { if (largeType) maxLines = 2 }
        val name = label(12, secondary).apply { if (largeType) maxLines = 2 }
        val traffic = label(12, secondary).apply { maxLines = if (largeType) 5 else 2 }
        var bound: Cell? = null
        private var shownRate = ""

        init {
            container.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(7)
            }
            container.setPaddingRelative(dp(13), dp(13), dp(13), dp(13))
            container.background = ripple(card, 22)
            container.minimumHeight = dp(76)
            container.isFocusable = true
            // Keep the icon beside the host. At large scales give the route, app
            // and counters the full card width below that two-line heading.
            val top = if (largeType) row().also { container.addView(it, MATCH_PARENT, WRAP_CONTENT) } else container
            top.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) })
            val info = row(true)
            top.addView(info, weight())
            val details = if (largeType) {
                info.addView(host, MATCH_PARENT, WRAP_CONTENT)
                info.addView(time, MATCH_PARENT, WRAP_CONTENT)
                container
            } else {
                val header = row()
                header.addView(host, weight())
                header.addView(time, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
                info.addView(header, MATCH_PARENT, WRAP_CONTENT)
                info
            }
            for (field in listOf(chain, name, traffic)) details.addView(field,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
            container.setOnClickListener { bound?.let { cell -> cell.item?.let { detail(it, cell.closed) } } }
        }

        fun bind(cell: Cell, statsOnly: Boolean) {
            val r = requireNotNull(cell.item)
            val previous = if (statsOnly) bound?.item else null
            bound = cell
            if (!statsOnly) {
                host.text = destination(r)
                val group = r.path.lastOrNull()?.takeIf { r.path.size > 1 }
                chain.text = listOfNotNull(route(r), group).joinToString("  ‹  ")
                chain.setTextColor(when (r.route) {
                    ObservedConnection.Route.DIRECT -> good
                    ObservedConnection.Route.PROXY -> accent
                    ObservedConnection.Route.UNKNOWN -> secondary
                })
                name.text = owner(r) + "  ·  " + r.network
                icon.clearColorFilter()
                // Keep the source package's resources for adaptive/OEM icons.
                val drawable = runCatching { r.icon?.newDrawable() }.getOrNull()
                if (drawable == null) {
                    icon.setImageResource(R.drawable.ic_baseline_apps)
                    icon.setColorFilter(secondary)
                } else icon.setImageDrawable(drawable)
            }
            if (previous == null || previous.seen != r.seen) {
                val elapsed = duration(r.seen - r.start)
                if (time.text != elapsed) time.text = elapsed
            }
            if (previous != null && previous.up == r.up && previous.down == r.down &&
                previous.upRate == r.upRate && previous.downRate == r.downRate) return
            val summary = context.getString(R.string.requests_total, bytes(r.up + r.down))
            if (!cell.closed && (previous == null || previous.upRate != r.upRate || previous.downRate != r.downRate)) {
                shownRate = rate(r, compact = largeType)
            }
            val value = if (cell.closed) summary else shownRate + (if (largeType) "\n" else "   ") + summary
            if (traffic.text != value) traffic.text = value
        }
    }

    private inner class Rows : ListAdapter<Cell, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<Cell>() {
        override fun areItemsTheSame(a: Cell, b: Cell) = a.key == b.key
        override fun areContentsTheSame(a: Cell, b: Cell) = a == b
        override fun getChangePayload(a: Cell, b: Cell): Any? {
            val old = a.item ?: return null
            val next = b.item ?: return null
            return if (a.closed == b.closed && old.sameMetadata(next)) "stats" else null
        }
    }) {
        private var statusText = ""

        // A recording countdown is independent of the history list. A recycled or newly
        // inserted heading always binds the latest value, including after an async diff.
        fun updateStatus(text: String) {
            if (text == statusText) return
            statusText = text
            if (currentList.firstOrNull()?.key == "status") notifyItemChanged(0, "status")
        }

        override fun getItemViewType(position: Int) = when {
            getItem(position).item != null -> 1
            getItem(position).key == "empty" -> 2
            else -> 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            if (type == 1) return ConnectionHolder(row(largeType))
            val text = if (type == 2) messageLabel(dp(8)) else label(13, secondary).apply {
                maxLines = 4
                setPadding(dp(8), dp(9), dp(8), dp(8))
            }
            text.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            return Heading(text)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val cell = getItem(position)
            if (holder is ConnectionHolder) holder.bind(cell, false)
            else (holder.itemView as TextView).text = if (cell.key == "status") statusText else cell.title
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (holder is ConnectionHolder && payloads.isNotEmpty()) holder.bind(getItem(position), true)
            else onBindViewHolder(holder, position)
        }
    }
}

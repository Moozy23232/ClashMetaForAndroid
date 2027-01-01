package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.util.resolveThemedColor
import com.google.android.material.dialog.MaterialAlertDialogBuilder

private fun Context.sheetAction(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(this).apply {
    stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
    contentDescription = getString(label)
    setImageResource(icon)
    setColorFilter(resolveThemedColor(R.attr.dashTextPrimary))
    background = android.graphics.drawable.InsetDrawable(getDrawable(R.drawable.bg_dash_toolbar_button), dp(5))
    setPadding(dp(13), dp(13), dp(13), dp(13))
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    setOnClickListener { onClick() }
}

/** The dialog owns insets and dismissal. Each shortcut owns its content and temporary state. */
open class DashboardSheet internal constructor(
    context: Context, title: String, close: () -> Unit, headerGapDp: Int = 12,
) : LinearLayout(context) {
    protected val actions = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val dismiss = context.sheetAction(R.drawable.ic_baseline_close, R.string.close, close)
    private val header = object : LinearLayout(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            // Close stays at the physical right edge. Reserve equal title gutters
            // without padding either outer control away from its edge.
            val hit = context.dp(48)
            val side = maxOf(1, actions.childCount) * hit
            actions.layoutParams.width = side
            (dismiss.layoutParams as LayoutParams).leftMargin = side - hit
            super.onMeasure(widthSpec, heightSpec)
        }
    }
    protected val heading = context.widgetText(17, true)

    init {
        orientation = VERTICAL
        val side = context.dp(16)
        setPadding(side, 0, side, context.dp(12))
        addView(View(context).apply {
            background = GradientDrawable().apply {
                setColor(context.resolveThemedColor(R.attr.dashTextSecondary))
                cornerRadius = context.dp(2).toFloat()
            }
        }, LayoutParams(context.dp(28), context.dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = resources.getDimensionPixelSize(R.dimen.bottom_sheet_background_padding_top)
        })
        header.gravity = Gravity.CENTER_VERTICAL
        header.layoutDirection = LAYOUT_DIRECTION_LTR
        header.addView(actions, LayoutParams(context.dp(48), WRAP_CONTENT))
        header.addView(heading.apply {
            text = title
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(6), 0, context.dp(6), 0)
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(dismiss)
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = context.dp(8)
            bottomMargin = context.dp(headerGapDp)
        })
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val cap = (resources.displayMetrics.heightPixels * 0.84f).toInt()
        val height = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) cap
            else minOf(MeasureSpec.getSize(heightSpec), cap)
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height,
            if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST))
    }
}

class ProfileQuickSheet(
    context: Context, profile: QuickProfile, close: () -> Unit,
    update: () -> Unit, details: () -> Unit, all: () -> Unit,
) : DashboardSheet(context, profile.name, close) {
    private val content = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        if (profile.canUpdate) actions.addView(context.sheetAction(R.drawable.ic_baseline_sync,
            R.string.dash_refresh_profile, update))
        actions.addView(context.sheetAction(R.drawable.ic_outline_article, R.string.sheet_details, details))
        val counts = listOf(R.string.dash_proxy_groups to profile.groups, R.string.sheet_proxies to profile.proxies,
            R.string.sheet_rules to profile.rules, R.string.sheet_providers to profile.providers)
            .mapNotNull { (label, value) -> value?.let { label to it } }
        if (counts.isNotEmpty()) {
            section(R.string.sheet_profile_counts)
            val columns = if (resources.configuration.fontScale > 1.5f) 1 else 2
            for (pair in counts.chunked(columns)) {
                val row = LinearLayout(context)
                for ((index, stat) in pair.withIndex()) {
                    val tile = LinearLayout(context).apply {
                        orientation = VERTICAL
                        setBackgroundResource(R.drawable.bg_dash_card_inner)
                        val side = context.dp(14)
                        val vertical = context.dp(9)
                        setPadding(side, vertical, side, vertical)
                        addView(context.widgetText(21, true).apply {
                            text = stat.second.toString()
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        addView(context.widgetText(13).apply {
                            setText(stat.first)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                    }
                    row.addView(tile, LayoutParams(0, MATCH_PARENT, 1f).apply {
                        if (index > 0) marginStart = context.dp(8)
                    })
                }
                content.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = context.dp(6)
                })
            }
        }
        if (profile.usage != null || profile.expiry != null) {
            section(R.string.sheet_subscription)
            profile.usage?.let { usage ->
                content.addView(context.widgetText(16, true).apply {
                    text = usage
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                profile.progress?.let { level ->
                    content.addView(UsageBarView(context).apply { usageProgress = level },
                        LayoutParams(MATCH_PARENT, context.dp(22)))
                }
            }
            profile.expiry?.let { field(R.string.sheet_expiry, it) }
        }
        section(R.string.dash_profile_card)
        field(R.string.sheet_source_type, profile.type)
        profile.updated?.let { field(R.string.update_time, it) }
        content.addView(context.widgetText(16, true).apply {
            setText(R.string.sheet_open_profiles)
            gravity = Gravity.CENTER
            minimumHeight = context.dp(52)
            isFocusable = true
            setBackgroundResource(R.drawable.bg_dash_toolbar_button)
            setOnClickListener { all() }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
        addView(NestedScrollView(context).apply { addView(content) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun section(label: Int) {
        content.addView(context.widgetText(16, true).apply {
            setText(label)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        },
            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(6)
                bottomMargin = context.dp(6)
            })
    }

    private fun field(label: Int, value: String) {
        content.addView(LinearLayout(context).apply {
            minimumHeight = context.dp(44)
            gravity = Gravity.CENTER_VERTICAL
            addView(context.widgetText(14).apply {
                setText(label)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(context.widgetText(14, true).apply {
                text = value
                gravity = Gravity.END
            }, LayoutParams(0, WRAP_CONTENT, 1.4f))
        })
    }
}

/** Uses the proxy page's real node renderer. Search and group selection belong only to this sheet. */
class GroupQuickSheet(
    context: Context, private val names: List<String>, initial: String, private val offline: Boolean,
    close: () -> Unit, all: () -> Unit, private val request: (String, GroupAction) -> Unit,
) : DashboardSheet(context, initial, close) {
    private var name = initial
    private var group: QuickGroup? = null
    private var busy = false
    private var picker: android.app.Dialog? = null
    private val config = ProxyViewConfig(context, 2)
    private val manager = GridLayoutManager(context, 2)
    private val nodes = Nodes()
    private val list = RecyclerView(context)
    private val message = context.widgetText(13)
    private val input = EditText(context)
    private val locate = context.sheetAction(R.drawable.ic_dash_locate, R.string.sheet_locate) {
        input.setText("")
        val index = nodes.rows.indexOfFirst { it.name == group?.current }
        if (index >= 0) manager.scrollToPositionWithOffset(index, 0)
    }
    private val test = context.sheetAction(R.drawable.ic_baseline_flash_on, R.string.delay_test) {
        act(GroupAction.Test())
    }

    init {
        require(initial in names)
        heading.apply {
            minimumHeight = context.dp(48)
            isFocusable = true
            setBackgroundResource(R.drawable.bg_dash_toolbar_button)
            setOnClickListener { chooseGroup() }
        }
        updateName()
        actions.addView(context.sheetAction(R.drawable.ic_dash_nav_proxy, R.string.sheet_open_proxy, all))
        message.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = GONE
        }
        addView(message, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.layoutManager = manager
        list.adapter = nodes
        list.itemAnimator = null
        list.isVerticalFadingEdgeEnabled = true
        list.setFadingEdgeLength(context.dp(18))
        addView(list, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val footer = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        input.apply {
            hint = context.getString(R.string.sheet_nodes)
            setSingleLine(true)
            configureSingleLineStartAligned()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            textSize = 15f
            minimumHeight = context.dp(52)
            setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
            setHintTextColor(context.resolveThemedColor(R.attr.dashTextSecondary))
            setBackgroundResource(R.drawable.bg_dash_toolbar_button)
            setPaddingRelative(context.dp(16), context.dp(6), context.dp(16), context.dp(6))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { filter(reset = true) }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })
        }
        footer.addView(input, LayoutParams(0, WRAP_CONTENT, 1f))
        if (!offline) {
            footer.addView(locate)
            footer.addView(test)
        }
        addView(footer, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        // On a drag the host already knows the exact visible height. A weighted
        // WRAP_CONTENT first lays out a taller list, only to shrink it again after
        // measuring the footer. Keep intrinsic measurement for the natural peek.
        list.layoutParams.height = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) 0 else WRAP_CONTENT
        val available = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val columns = (available / (context.dp(142) * resources.configuration.fontScale)).toInt().coerceIn(1, 3)
        if (manager.spanCount != columns) {
            config.proxyLine = columns
            manager.spanCount = columns
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onDetachedFromWindow() {
        picker?.dismiss()
        picker = null
        super.onDetachedFromWindow()
    }

    private fun updateName() {
        heading.text = if (names.size > 1) "▾  $name" else name
        heading.contentDescription = context.getString(R.string.sheet_group) + ", " + name
        heading.isEnabled = names.size > 1
    }

    private fun chooseGroup() {
        if (names.size < 2 || busy) return
        picker = MaterialAlertDialogBuilder(context).setTitle(R.string.sheet_group)
            .setItems(names.toTypedArray()) { _, index ->
                if (!isAttachedToWindow || name == names[index]) return@setItems
                name = names[index]
                updateName()
                group = null
                input.setText("")
                start()
            }
            .show()
    }

    fun start() = act(GroupAction.Load)

    private fun act(action: GroupAction) {
        if (busy || (offline && action != GroupAction.Load)) return
        if (action is GroupAction.Select &&
            (group?.selectable != true || action.node == group?.current)) return
        busy = true
        if (action is GroupAction.Test) nodes.update(nodes.rows, action)
        heading.isEnabled = false
        locate.isEnabled = false
        test.isEnabled = false
        notice(when (action) {
            GroupAction.Load -> R.string.sheet_loading
            is GroupAction.Select -> R.string.sheet_selecting
            is GroupAction.Test -> R.string.sheet_testing
        })
        request(name, action)
    }

    fun complete(target: String, result: QuickGroup?, failed: Boolean = false) {
        if (target != name || (result != null && result.name != name)) return
        busy = false
        updateName()
        group = result
        test.isEnabled = result != null
        locate.isEnabled = result?.current?.isNotBlank() == true
        filter(reset = false)
        if (failed && result != null) notice(R.string.sheet_change_failed)
    }

    private fun filter(reset: Boolean) {
        val current = group
        val rows = current?.search(input.text.toString()).orEmpty()
        // Typing during a test keeps its indicator. A completed request clears it.
        nodes.update(rows, if (busy) nodes.checking else null)
        if (reset) list.scrollToPosition(0)
        if (!busy) notice(when {
            current == null -> R.string.sheet_load_failed
            nodes.rows.isEmpty() -> R.string.sheet_no_matches
            offline -> R.string.proxy_offline_preview
            !current.selectable -> R.string.sheet_readonly
            else -> R.string.sheet_count
        })
    }

    private fun notice(label: Int) = with(message) {
        visibility = VISIBLE
        if (label == R.string.sheet_count) {
            text = context.getString(label, nodes.rows.size) +
                group?.current.orEmpty().takeIf { it.isNotBlank() }?.let { "  ·  $it" }.orEmpty()
        } else setText(label)
        val retry = label == R.string.sheet_load_failed
        maxLines = if (retry) 3 else 1
        minimumHeight = context.dp(if (retry) 48 else 24)
        setOnClickListener(if (retry) OnClickListener { start() } else null)
        isClickable = retry
        isFocusable = retry
    }

    private class Holder(val card: ProxyView) : RecyclerView.ViewHolder(card)

    private inner class Nodes : RecyclerView.Adapter<Holder>() {
        var rows = emptyList<Proxy>()
            private set
        var checking: GroupAction.Test? = null
            private set
        private var parent = ProxyState("")
        private var selectable = false

        fun update(next: List<Proxy>, test: GroupAction.Test?) {
            val previous = rows
            val selected = parent.now
            val priorTest = checking
            val wasSelectable = selectable
            rows = next
            checking = test
            parent = ProxyState(group?.current.orEmpty())
            selectable = !offline && group?.selectable == true

            // A search or delay sort can change the visible order. Only address
            // individual rows when the same names still occupy the same positions.
            if (previous.size != next.size || previous.indices.any { previous[it].name != next[it].name }) {
                notifyDataSetChanged()
            } else if (wasSelectable != selectable || (priorTest != null && priorTest.node == null) ||
                (test != null && test.node == null)) {
                notifyItemRangeChanged(0, next.size)
            } else {
                next.forEachIndexed { i, node ->
                    if (previous[i] != node || (selected == node.name) != (parent.now == node.name) ||
                        (priorTest?.node == node.name) != (test?.node == node.name)) {
                        notifyItemChanged(i)
                    }
                }
            }
        }

        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ProxyView(context, config))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val node = rows[position]
            val state = ProxyViewState(config, node, parent, null)
            state.testing = checking?.let { it.node == null || it.node == node.name } == true
            state.update(true)
            holder.card.apply {
                this.state = state
                contentDescription = listOfNotNull(state.title, state.subtitle,
                    if (state.selected) context.getString(R.string.sheet_selected) else null,
                    if (offline) null else state.delayDescription
                ).joinToString(", ")
                setOnClickListener(if (selectable) OnClickListener { act(GroupAction.Select(node.name)) } else null)
                isClickable = selectable
                isFocusable = !offline
                onDelayClick = if (offline) null else ({ act(GroupAction.Test(node.name)) })
                // Keyboard and accessibility users can test a node without hitting the small pill.
                setOnLongClickListener(if (offline) null else OnLongClickListener {
                    act(GroupAction.Test(node.name))
                    true
                })
                isLongClickable = !offline
                invalidate()
            }
        }
    }
}

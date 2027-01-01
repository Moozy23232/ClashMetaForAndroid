package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlin.math.roundToInt

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

private val WIDGET_BOLD_TYPEFACE: Typeface by lazy(LazyThreadSafetyMode.NONE) {
    Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
}

internal fun Context.widgetText(size: Int, strong: Boolean = false) = TextView(this).apply {
    textSize = size.toFloat()
    if (strong) typeface = WIDGET_BOLD_TYPEFACE
    setTextColor(resolveThemedColor(if (strong) R.attr.dashTextPrimary else R.attr.dashTextSecondary))
}

internal fun EditText.configureSingleLineStartAligned() {
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    var scrolling = !text.isNullOrEmpty()
    ellipsize = if (scrolling) null else TextUtils.TruncateAt.END
    setHorizontallyScrolling(scrolling)
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val next = !s.isNullOrEmpty()
            if (next != scrolling) {
                scrolling = next
                ellipsize = if (next) null else TextUtils.TruncateAt.END
                setHorizontallyScrolling(next)
                if (!next) scrollTo(0, 0)
            }
        }
    })
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!text.isNullOrEmpty() && layout != null) {
            bringPointIntoView(selectionEnd.coerceAtLeast(0))
        }
    }
}

internal fun Context.glyph(icon: Int, accent: Boolean = false) = ImageView(this).apply {
    setImageResource(icon)
    setColorFilter(resolveThemedColor(if (accent) R.attr.dashAccent else R.attr.dashTextPrimary))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Apply column insets before RecyclerView measures any rows, including on the first frame. */
class DashboardList(context: Context, attrs: AttributeSet?) : RecyclerView(context, attrs) {
    internal val surfacePress = DashboardSurfacePress(this)

    init {
        // The last 2dp in each row are only part of an 8dp gap. Let the system
        // draw the rest of its shadow there. The inset host still clips the viewport.
        clipChildren = false
    }

    private var draggingMode: DashboardModeGroup? = null
    internal var onSurfaceDown: ((MotionEvent) -> Unit)? = null

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val intercepted = super.onInterceptTouchEvent(event)
        if (intercepted && event.actionMasked == MotionEvent.ACTION_MOVE) {
            // RecyclerView will send a child CANCEL. Keep only the visual owner, never
            // its click, for the remainder of this same finger's real list gesture.
            draggingMode = findViewById<DashboardModeGroup>(R.id.outbound_modes)
                ?.takeIf { it.takeOverScroll(event) }
        }
        return intercepted
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        surfacePress.observe(event)
        draggingMode?.let { if (!it.continueScroll(event)) draggingMode = null }
        val handled = super.dispatchTouchEvent(event)
        if (handled && event.actionMasked == MotionEvent.ACTION_DOWN) onSurfaceDown?.invoke(event)
        return handled
    }

    internal fun resetContact() {
        surfacePress.reset()
        draggingMode?.settle()
        draggingMode = null
    }

    internal var header: View? = null
    internal var sway: DashboardSway? = null
    internal var pageSelected = true
        set(value) {
            field = value
            findViewById<StatusCardLayout>(R.id.status_card)?.motion?.sync()
            if (!value) {
                resetContact()
                findViewById<DashboardModeGroup>(R.id.outbound_modes)?.settle()
            }
            sway?.sync()
        }
    var occluded = false
        set(value) {
            if (field == value) return
            field = value
            findViewById<StatusCardLayout>(R.id.status_card)?.motion?.sync()
            if (value) resetContact()
            sway?.sync()
        }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) resetContact()
        sway?.sync()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && !isShown) resetContact()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sway?.attach()
    }

    override fun onDetachedFromWindow() {
        resetContact()
        sway?.detach()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val max = resources.getDimensionPixelSize(R.dimen.widget_max_width)
        val side = maxOf(resources.getDimensionPixelSize(R.dimen.widget_side),
            (MeasureSpec.getSize(widthSpec) - max + 1) / 2) - context.dp(6)
        val top = header?.let {
            it.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            maxOf(context.dp(64), it.measuredHeight - (parent as View).paddingTop)
        } ?: paddingTop
        if (paddingLeft != side || paddingTop != top) {
            val manager = layoutManager as? LinearLayoutManager
            val firstTop = manager?.findViewByPosition(0)?.top
            if (firstTop != null && firstTop >= paddingTop) manager.scrollToPositionWithOffset(0, 0)
            setPadding(side, top, side, paddingBottom)
        }
        super.onMeasure(widthSpec, heightSpec)
    }
}

class DashboardHeader(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val title = getChildAt(0) as TextView
        val actions = getChildAt(1)
        measureChild(actions, widthSpec, heightSpec)
        val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val stack = title.paint.measureText(title.text.toString()) + actions.measuredWidth > width
        orientation = if (stack) VERTICAL else HORIZONTAL
        val params = title.layoutParams as LayoutParams
        params.width = if (stack) MATCH_PARENT else 0
        params.weight = if (stack) 0f else 1f
        (actions.layoutParams as LayoutParams).gravity = if (stack) Gravity.END else Gravity.CENTER_VERTICAL
        super.onMeasure(widthSpec, heightSpec)
    }
}

/** Existing bound cards keep their own listeners and history as their holders move. */
internal class DashboardBoard(
    private val list: DashboardList,
    actions: View,
    initial: DashboardLayout,
    private val cards: Map<DashboardWidget, View>,
    private val preview: (DashboardLayout) -> Unit,
    private val save: (DashboardLayout) -> Unit,
    private val settings: (DashboardLayout, (DashboardLayout) -> Unit) -> Unit,
) {
    private val context = list.context
    private val cardElevation = context.resources.displayMetrics.density *
        if (ColorUtils.calculateLuminance(context.resolveThemedColor(R.attr.dashCard)) < 0.5) 5f else 4f
    private val edit = checkNotNull(actions.findViewById<ImageButton>(R.id.widget_edit))
    private val reset = checkNotNull(actions.findViewById<ImageButton>(R.id.widget_reset))
    private val cancel = checkNotNull(actions.findViewById<ImageButton>(R.id.widget_cancel))
    private val cardFocusable = cards.mapValues { it.value.isFocusable }
    private val focusPolicy = cards.mapValues { (it.value as ViewGroup).descendantFocusability }
    private var committed = initial
    private var draft = initial
    var editing = false
        private set
    private var available = emptyList<DashboardWidget>()
    private val adapter = Rows()
    private val sway = DashboardSway(list)
    private val drag = object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG)
                (viewHolder?.itemView as? SwayRow)?.held = true
            super.onSelectedChanged(viewHolder, actionState)
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            (viewHolder.itemView as? SwayRow)?.held = false
        }

        override fun isLongPressDragEnabled() = false
        override fun isItemViewSwipeEnabled() = false
        override fun getDragDirs(rv: RecyclerView, holder: RecyclerView.ViewHolder) =
            if (editing && holder.bindingAdapterPosition in draft.cards.indices)
                super.getDragDirs(rv, holder) else 0

        override fun canDropOver(rv: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) =
            editing && target.bindingAdapterPosition in draft.cards.indices

        override fun onMove(rv: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) =
            move(current.bindingAdapterPosition, target.bindingAdapterPosition)

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
    }

    private val touch = ItemTouchHelper(drag)

    init {
        list.sway = sway
        if (list.isAttachedToWindow) sway.attach()
        list.layoutManager = LinearLayoutManager(context)
        list.itemAnimator = null
        list.adapter = adapter
        list.onSurfaceDown = ::pressSurface
        touch.attachToRecyclerView(list)
        edit.setOnClickListener {
            if (editing) {
                committed = draft
                editing = false
                save(committed)
            } else {
                editing = true
            }
            render()
        }
        reset.setOnClickListener { draft = DashboardLayout(); render(); list.scrollToPosition(0) }
        cancel.setOnClickListener { cancel() }
        render()
    }

    fun cancel(): Boolean {
        if (!editing) return false
        editing = false
        draft = committed
        render()
        return true
    }

    internal fun move(from: Int, to: Int): Boolean {
        if (!editing || from !in draft.cards.indices || to !in draft.cards.indices || from == to) return false
        val manager = list.layoutManager as LinearLayoutManager
        val first = manager.findFirstVisibleItemPosition()
        val offset = manager.findViewByPosition(first)?.let { it.top - list.paddingTop }
        draft = draft.move(from, to)
        adapter.notifyItemMoved(from, to)
        // Keep the viewport anchored to its slot when dragging the first visible card.
        if (offset != null && (from == first || to == first))
            manager.scrollToPositionWithOffset(first, offset)
        return true
    }

    private fun showMove(anchor: View, card: DashboardWidget) {
        val position = draft.cards.indexOf(card)
        PopupMenu(context, anchor).apply {
            menu.add(0, 1, 0, R.string.widget_up).isEnabled = position > 0
            menu.add(0, 2, 1, R.string.widget_down).isEnabled = position < draft.cards.lastIndex
            setOnMenuItemClickListener {
                val from = draft.cards.indexOf(card)
                val to = from + if (it.itemId == 1) -1 else 1
                if (move(from, to)) list.scrollToPosition(to)
                true
            }
            show()
        }
    }

    private fun render() {
        list.resetContact()
        sway.edit(editing)
        available = if (editing) DashboardWidget.entries.filterNot(draft.cards::contains) else emptyList()
        edit.setImageResource(if (editing) R.drawable.ic_dash_check else R.drawable.ic_baseline_edit)
        edit.contentDescription = context.getString(if (editing) R.string.widget_finish else R.string.widget_edit)
        reset.visibility = if (editing) View.VISIBLE else View.GONE
        cancel.visibility = reset.visibility
        preview(draft)
        adapter.notifyDataSetChanged()
    }

    private fun pressSurface(event: MotionEvent) {
        if (editing) return
        // Observe the list's DOWN even when it was consumed to stop a fling.
        val item = list.findChildViewUnder(event.x, event.y) ?: return
        val frame = (list.getChildViewHolder(item) as? Row)?.box ?: return
        if (frame.childCount != 1) return
        val card = frame.getChildAt(0)
        val x = event.x - item.x - frame.x - card.x
        val y = event.y - item.y - frame.y - card.y
        if (card.isEnabled && card.isShown && x >= 0 && x < card.width && y >= 0 && y < card.height)
            list.surfacePress.begin(card, x, y)
    }

    // A vertical RecyclerView first measures rows with an unbounded height.
    // Size the edit shield after the content, even when it's the only MATCH_PARENT child.
    private inner class CardFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.layoutParams.height == MATCH_PARENT) child.measure(
                    MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
            }
        }
    }

    private inner class Row(val box: FrameLayout) : RecyclerView.ViewHolder(
        SwayRow(context, box).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
    )

    private inner class Rows : RecyclerView.Adapter<Row>() {
        init { setHasStableIds(true) }

        override fun getItemCount() = draft.cards.size + if (editing) 1 + available.size else 0
        override fun getItemViewType(position: Int) = when {
            position < draft.cards.size -> draft.cards[position].ordinal
            position == draft.cards.size -> DashboardWidget.entries.size
            else -> DashboardWidget.entries.size + 1 + available[position - draft.cards.size - 1].ordinal
        }
        override fun getItemId(position: Int) = getItemViewType(position).toLong()

        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            Row(CardFrame(context))

        override fun onViewDetachedFromWindow(holder: Row) {
            list.surfacePress.unbind(holder.box)
            (holder.itemView as SwayRow).resetPose()
        }

        override fun onViewRecycled(holder: Row) {
            list.surfacePress.unbind(holder.box)
            (holder.itemView as SwayRow).held = false
        }

        override fun onBindViewHolder(holder: Row, position: Int) = with(holder.box) {
            list.surfacePress.unbind(this)
            (holder.itemView as SwayRow).seed = if (editing && position < draft.cards.size)
                draft.cards[position].ordinal else -1
            removeAllViews()
            val margin = context.dp(6)
            val gap = context.dp(8)
            val params = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            params.setMargins(margin, margin, margin, gap - margin)
            when {
                position < draft.cards.size -> {
                    val key = draft.cards[position]
                    val card = cards.getValue(key)
                    (card.parent as? ViewGroup)?.removeView(card)
                    // Edit controls must remain above their card in the touch and draw order.
                    card.elevation = if (editing) 0f else cardElevation
                    addView(card, params)
                    card.importantForAccessibility = if (editing) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    card.isFocusable = !editing && cardFocusable.getValue(key)
                    (card as ViewGroup).descendantFocusability = if (editing) ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        else focusPolicy.getValue(key)
                    if (editing) addControls(holder, key)
                }
                position == draft.cards.size -> {
                    val hint = context.widgetText(13).apply {
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPaddingRelative(0, context.dp(8), 0, context.dp(8))
                        text = listOfNotNull(
                            context.getString(R.string.widget_drag),
                            context.getString(R.string.widget_addable).takeIf { available.isNotEmpty() }
                        ).joinToString("\n\n")
                    }
                    addView(hint, params)
                }
                else -> addView(addRow(available[position - draft.cards.size - 1]), params)
            }
        }
    }

    private fun addControls(holder: Row, key: DashboardWidget) = with(context) {
        val row = holder.box
        val title = getString(key.label)
        // A single focusable surface blocks live power, mode and update actions while editing.
        val cover = View(this).apply {
            isFocusable = true
            contentDescription = getString(R.string.widget_reorder, title)
            setBackgroundResource(R.drawable.bg_dashboard_cover)
            setOnClickListener { showMove(it, key) }
            setOnLongClickListener {
                if (!editing || holder.bindingAdapterPosition == RecyclerView.NO_POSITION) false
                else { touch.startDrag(holder); true }
            }
        }
        row.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val fixed = key == DashboardWidget.Status
        val action = ImageButton(this).apply {
            contentDescription = if (fixed) getString(R.string.widget_settings)
                else getString(R.string.widget_remove, title)
            setBackgroundResource(R.drawable.bg_dash_ripple_circle)
            stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
            setImageResource(if (fixed) R.drawable.ic_baseline_settings else R.drawable.ic_widget_remove)
            setColorFilter(resolveThemedColor(if (fixed) R.attr.dashTextPrimary else R.attr.dashAccent))
            setPaddingRelative(dp(25), dp(5), dp(5), dp(25))
            setOnClickListener {
                if (!editing) return@setOnClickListener
                if (fixed) {
                    settings(draft) { changed ->
                        if (editing) { draft = changed; render() }
                    }
                } else {
                    draft = draft.remove(key)
                    render()
                }
            }
        }
        val disc = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(resolveThemedColor(R.attr.dashCardInner))
            }
            elevation = dp(2).toFloat()
        }
        val corner = Gravity.TOP or Gravity.END
        row.addView(disc, FrameLayout.LayoutParams(dp(26), dp(26), corner).apply {
            topMargin = dp(1)
            marginEnd = dp(1)
        })
        action.elevation = disc.elevation
        row.addView(action, FrameLayout.LayoutParams(dp(48), dp(48), corner))
    }

    private fun addRow(card: DashboardWidget) = LinearLayout(context).apply {
        minimumHeight = context.dp(64)
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_dash_toolbar_button)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
        setPaddingRelative(context.dp(18), context.dp(8), context.dp(18), context.dp(8))
        addView(context.glyph(card.icon), context.dp(22), context.dp(22))
        addView(context.widgetText(16, true).apply {
            setText(card.label)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(12)
                marginEnd = context.dp(8)
            })
        addView(context.glyph(R.drawable.ic_baseline_add, true), context.dp(22), context.dp(22))
        isFocusable = true
        contentDescription = context.getString(R.string.widget_add, context.getString(card.label))
        setOnClickListener {
            if (editing) {
                draft = draft.add(card)
                render()
                list.scrollToPosition(draft.cards.lastIndex)
            }
        }
    }
}

internal class DashboardMetric(context: Context, widget: DashboardWidget) : LinearLayout(context) {
    private val value = context.widgetText(22, true).apply {
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }
    private val caption = context.widgetText(13).apply {
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    init {
        orientation = VERTICAL
        val x = resources.getDimensionPixelSize(R.dimen.widget_inner_x)
        val y = resources.getDimensionPixelSize(R.dimen.widget_inner_y)
        setPadding(x, y, x, y)
        setBackgroundResource(R.drawable.bg_dashboard_surface)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(context.glyph(widget.icon), context.dp(18), context.dp(18))
            addView(context.widgetText(16, true).apply {
                setText(widget.label)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            },
                LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = context.dp(8) })
        })
        addView(value, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
        addView(caption, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
        set(null, null)
    }

    fun set(text: String?, hint: String?) {
        value.text = text ?: context.getString(R.string.unavailable)
        caption.text = hint
        caption.visibility = if (hint.isNullOrEmpty()) GONE else VISIBLE
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.service.model.Profile
import java.util.UUID

/** Keep the current service objects. Removed entries disappear and new ones retain service order. */
fun List<Profile>.inDisplayOrder(saved: String): List<Profile> {
    if (saved.isEmpty()) return this
    val available = associateByTo(linkedMapOf()) { it.uuid.toString() }
    val sorted = ArrayList<Profile>(size)
    saved.splitToSequence(',').forEach { id -> available.remove(id)?.let(sorted::add) }
    sorted.addAll(available.values)
    return sorted
}

internal class ProfileOrderSheet(
    context: Context, profiles: List<Profile>, close: () -> Unit, save: (List<UUID>) -> Unit,
) : DashboardSheet(context, context.getString(R.string.profiles_sort), close) {
    private val rows = profiles.map { it.uuid to it.name }.toMutableList()
    private val list = RecyclerView(context)
    private val helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0,
    ) {
        override fun isLongPressDragEnabled() = false
        override fun onMove(parent: RecyclerView, source: RecyclerView.ViewHolder,
                            target: RecyclerView.ViewHolder) =
            move(source.bindingAdapterPosition, target.bindingAdapterPosition)
        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
    })

    private fun action(icon: Int) = ImageButton(context).apply {
        layoutParams = LayoutParams(context.dp(48), context.dp(48))
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
        background = context.getDrawable(R.drawable.bg_profiles_action)
        setImageResource(icon)
        setColorFilter(context.resolveThemedColor(R.attr.dashTextPrimary))
        val pad = context.dp(13)
        setPadding(pad, pad, pad, pad)
    }

    init {
        actions.addView(action(R.drawable.ic_dash_check).apply {
            contentDescription = context.getString(R.string.save)
            setOnClickListener { save(rows.map { it.first }) }
        })
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = Entries()
        helper.attachToRecyclerView(list)
        addView(list, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun move(from: Int, to: Int): Boolean {
        if (from !in rows.indices || to !in rows.indices || from == to) return false
        rows.add(to, rows.removeAt(from))
        list.adapter?.notifyItemMoved(from, to)
        return true
    }

    private inner class Entry(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        val name = context.widgetText(16, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val previous = action(R.drawable.ic_dash_arrow_up)
        val next = action(R.drawable.ic_dash_arrow_down)

        init {
            row.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = context.dp(6)
            }
            row.gravity = Gravity.CENTER_VERTICAL
            row.setBackgroundResource(R.drawable.bg_dash_inner_row)
            row.minimumHeight = context.dp(60)
            row.setPaddingRelative(context.dp(14), context.dp(5), 0, context.dp(5))
            row.addView(name, LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(previous)
            row.addView(next)
            previous.setOnClickListener { step(-1) }
            next.setOnClickListener { step(1) }
            row.addView(context.glyph(R.drawable.ic_baseline_view_list).apply {
                val pad = context.dp(12)
                setPadding(pad, pad, pad, pad)
                contentDescription = context.getString(R.string.profiles_drag)
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && bindingAdapterPosition >= 0) {
                        helper.startDrag(this@Entry)
                    }
                    false
                }
            }, LayoutParams(context.dp(48), context.dp(48)))
        }

        private fun step(direction: Int) {
            val pos = bindingAdapterPosition
            if (move(pos, pos + direction)) list.scrollToPosition(pos + direction)
        }
    }

    private inner class Entries : RecyclerView.Adapter<Entry>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Entry(LinearLayout(context))
        override fun onBindViewHolder(holder: Entry, position: Int) {
            val label = rows[position].second
            holder.name.text = label
            holder.previous.contentDescription = context.getString(R.string.profiles_earlier, label)
            holder.next.contentDescription = context.getString(R.string.profiles_later, label)
        }
    }
}

package com.github.kr328.clash.design.view

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import java.util.UUID

/** The picker receives presentation data and stable identities only, never profile sources. */
data class DashboardProfileChoice(val id: UUID, val name: String, val type: String, val active: Boolean)

class ProfileSwitcherSheet(
    context: Context, choices: List<DashboardProfileChoice>, close: () -> Unit,
    private val choose: (UUID) -> Unit,
) : DashboardSheet(context, context.getString(R.string.widget_switch_profile), close) {
    private var submitted = false

    init {
        val list = RecyclerView(context)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = Choices(choices)
        addView(list, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val active = choices.indexOfFirst { it.active }
        if (active > 0) list.scrollToPosition(active)
    }

    private class Row(context: Context) : LinearLayout(context) {
        val title = context.widgetText(16, true)
        val type = context.widgetText(13)
        val check = context.glyph(R.drawable.ic_dash_check, accent = true)

        init {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = context.dp(8)
            }
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(68)
            setPaddingRelative(context.dp(16), context.dp(12), context.dp(12), context.dp(12))
            isFocusable = true
            title.maxLines = 2
            title.ellipsize = TextUtils.TruncateAt.END
            title.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            type.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(title, MATCH_PARENT, WRAP_CONTENT)
                addView(type, MATCH_PARENT, WRAP_CONTENT)
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(check, LayoutParams(context.dp(22), context.dp(22)).apply { marginStart = context.dp(8) })
        }
    }

    private class Holder(val row: Row) : RecyclerView.ViewHolder(row)

    private inner class Choices(private val choices: List<DashboardProfileChoice>) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = choices.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(Row(context))
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = choices[position]
            holder.row.apply {
                title.text = item.name
                type.text = item.type
                isSelected = item.active
                check.visibility = if (item.active) View.VISIBLE else View.INVISIBLE
                contentDescription = listOfNotNull(item.name, item.type,
                    if (item.active) context.getString(R.string.sheet_selected) else null).joinToString(", ")
                setBackgroundResource(if (item.active) R.drawable.bg_dash_profile_active else R.drawable.bg_dash_inner_row)
                setOnClickListener(if (item.active) null else View.OnClickListener {
                    if (!submitted) {
                        submitted = true
                        choose(item.id)
                    }
                })
                isClickable = !item.active
            }
        }
    }
}

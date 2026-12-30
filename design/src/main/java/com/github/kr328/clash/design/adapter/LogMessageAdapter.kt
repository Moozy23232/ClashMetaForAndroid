package com.github.kr328.clash.design.adapter

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.common.compat.preferredLocale
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import java.text.SimpleDateFormat

class LogMessageAdapter(
    private val context: Context,
    private val copy: (LogMessage) -> Unit,
) : RecyclerView.Adapter<LogMessageAdapter.Holder>() {
    // RecyclerView binds on the main thread. Keep the formatter scoped to this configuration.
    private val time = SimpleDateFormat("HH:mm:ss.SSS", context.resources.configuration.preferredLocale)
    private val neutral = context.resolveThemedColor(R.attr.dashTextSecondary)
    private val warning = context.resolveThemedColor(R.attr.dashDelayWarn)
    private val error = context.resolveThemedColor(R.attr.dashDelayBad)

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val timestamp = checkNotNull(view.findViewById<TextView>(R.id.time_view))
        val level = checkNotNull(view.findViewById<TextView>(R.id.level_view))
        val message = checkNotNull(view.findViewById<TextView>(R.id.message_view))
        private val badge = GradientDrawable().apply {
            cornerRadius = 6 * view.resources.displayMetrics.density
        }
        private var tint: Int? = null

        init {
            level.background = badge
        }

        fun color(value: Int) {
            if (value == tint) return
            tint = value
            level.setTextColor(value)
            badge.setColor(ColorUtils.setAlphaComponent(value, 24))
        }
    }

    var messages: List<LogMessage> = emptyList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(context.layoutInflater.inflate(R.layout.adapter_log_message, parent, false)).also { holder ->
            holder.itemView.setOnLongClickListener {
                val item = messages.getOrNull(holder.bindingAdapterPosition) ?: return@setOnLongClickListener false
                copy(item)
                true
            }
        }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = messages[position]
        holder.timestamp.text = time.format(item.time)
        holder.level.text = item.level.name
        holder.color(when (item.level) {
            LogMessage.Level.Warning -> warning
            LogMessage.Level.Error -> error
            else -> neutral
        })
        holder.message.text = item.message
    }

    override fun getItemCount() = messages.size
}

package com.github.kr328.clash.design.adapter

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Provider
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.ProviderState
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.type

internal class ProviderAdapter(
    private val context: Context,
    providers: List<Provider>,
    private val requestUpdate: (Int, Provider) -> Boolean,
) : RecyclerView.Adapter<ProviderAdapter.Holder>() {
    private val states = providers.map(::ProviderState)
    private val attached = mutableMapOf<ProviderState, Holder>()

    class Holder(root: View) : RecyclerView.ViewHolder(root) {
        private val name = checkNotNull(root.findViewById<TextView>(R.id.title_view))
        private val details = checkNotNull(root.findViewById<TextView>(R.id.summary_view))
        private val icon = checkNotNull(root.findViewById<View>(R.id.update_view))
        private val progress = checkNotNull(root.findViewById<View>(R.id.progress_view))
        val action = checkNotNull(root.findViewById<View>(R.id.end_view))
        private var type = ""
        private val separator = root.resources.configuration.run {
            if (screenWidthDp < 260 * fontScale) "\n" else "  ·  "
        }
        var row: ProviderState? = null
            private set

        fun bind(state: ProviderState) {
            row = state
            val context = itemView.context
            name.text = state.provider.name
            type = state.provider.type(context)
            action.visibility = if (state.canUpdate) View.VISIBLE else View.GONE
            action.contentDescription = context.getString(R.string.update) + " " + state.provider.name
            refresh()
        }

        fun refresh() {
            val state = row ?: return
            action.isEnabled = state.canUpdate && !state.updating
            icon.visibility = if (state.updating) View.GONE else View.VISIBLE
            progress.visibility = if (state.updating) View.VISIBLE else View.GONE
            showElapsed(System.currentTimeMillis())
        }

        fun showElapsed(now: Long) {
            val state = row ?: return
            val summary = if (!state.canUpdate) type else {
                // Go's zero time may arrive as a negative Unix timestamp.
                val age = if (state.updatedAt > 0L) {
                    (now - state.updatedAt).elapsedIntervalString(itemView.context)
                } else "—"
                "$type$separator$age"
            }
            if (details.text != summary) details.text = summary
        }
    }

    fun updateElapsed() {
        val now = System.currentTimeMillis()
        for (holder in attached.values) holder.showElapsed(now)
    }

    fun requestUpdateAll() {
        // Results come back with the original sorted index. Never index a filtered list.
        for (index in states.indices) startUpdate(index)
    }

    private fun startUpdate(index: Int) {
        val state = states.getOrNull(index) ?: return
        if (!state.canUpdate || state.updating) return
        state.updating = true
        if (!requestUpdate(index, state.provider)) state.updating = false
        attached[state]?.refresh()
    }

    fun notifyUpdated(index: Int) = finishUpdate(index, success = false)
    fun notifyChanged(index: Int) = finishUpdate(index, success = true)

    private fun finishUpdate(index: Int, success: Boolean) {
        val state = states.getOrNull(index) ?: return
        if (!state.updating) return
        state.updating = false
        if (success) state.updatedAt = System.currentTimeMillis()
        attached[state]?.refresh()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(context.layoutInflater.inflate(R.layout.adapter_provider, parent, false)).also { holder ->
            holder.action.setOnClickListener { startUpdate(holder.bindingAdapterPosition) }
        }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(states[position])
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        attached[checkNotNull(holder.row)] = holder
        // A cached view can come back without onBindViewHolder after a background update.
        holder.refresh()
    }

    override fun onViewDetachedFromWindow(holder: Holder) {
        holder.row?.let { state -> if (attached[state] === holder) attached.remove(state) }
    }

    override fun getItemCount() = states.size
}

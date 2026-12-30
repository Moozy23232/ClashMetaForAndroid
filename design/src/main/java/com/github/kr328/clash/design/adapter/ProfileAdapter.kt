package com.github.kr328.clash.design.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.ProfilePageState
import com.github.kr328.clash.design.view.ProfileCard
import com.github.kr328.clash.service.model.Profile
import java.util.UUID

class ProfileAdapter(
    private val onClicked: (Profile) -> Unit,
    private val onMenuClicked: (Profile) -> Unit,
) : ListAdapter<Profile, ProfileAdapter.Holder>(object : DiffUtil.ItemCallback<Profile>() {
    override fun areItemsTheSame(oldItem: Profile, newItem: Profile) = oldItem.uuid == newItem.uuid
    override fun areContentsTheSame(oldItem: Profile, newItem: Profile) = oldItem == newItem
    override fun getChangePayload(oldItem: Profile, newItem: Profile): Any? =
        if (oldItem.active != newItem.active && oldItem.copy(active = newItem.active) == newItem)
            SelectionChanged else null
}) {
    class Holder(val card: ProfileCard) : RecyclerView.ViewHolder(card) {
        internal var boundId: UUID? = null
    }

    val states = ProfilePageState()

    internal fun updateElapsed(list: RecyclerView, now: Long = System.currentTimeMillis()) {
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? ProfileCard)?.refresh(now)
        }
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        // A cached row can re-enter without a bind after several minute ticks.
        holder.card.refresh(System.currentTimeMillis())
    }

    override fun onViewRecycled(holder: Holder) {
        holder.boundId = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.adapter_profile, parent, false) as ProfileCard
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.boundId = item.uuid
        holder.card.bind(item, { onClicked(item) }, { onMenuClicked(item) })
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        val item = getItem(position)
        if (holder.boundId == item.uuid && payloads.isNotEmpty() && payloads.all { it === SelectionChanged }) {
            holder.card.bindSelection(item, { onClicked(item) }, { onMenuClicked(item) })
        } else onBindViewHolder(holder, position)
    }

    private object SelectionChanged
}

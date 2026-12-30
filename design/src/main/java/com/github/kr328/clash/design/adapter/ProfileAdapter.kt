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

class ProfileAdapter(
    private val onClicked: (Profile) -> Unit,
    private val onMenuClicked: (Profile) -> Unit,
) : ListAdapter<Profile, ProfileAdapter.Holder>(object : DiffUtil.ItemCallback<Profile>() {
    override fun areItemsTheSame(oldItem: Profile, newItem: Profile) = oldItem.uuid == newItem.uuid
    override fun areContentsTheSame(oldItem: Profile, newItem: Profile) = oldItem == newItem
}) {
    class Holder(val card: ProfileCard) : RecyclerView.ViewHolder(card)
    val states = ProfilePageState()

    fun updateElapsed() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, TimeChanged)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.adapter_profile, parent, false) as ProfileCard
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.card.bind(item, { onClicked(item) }, { onMenuClicked(item) })
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === TimeChanged })
            holder.card.refresh(System.currentTimeMillis())
        else onBindViewHolder(holder, position)
    }

    private object TimeChanged
}

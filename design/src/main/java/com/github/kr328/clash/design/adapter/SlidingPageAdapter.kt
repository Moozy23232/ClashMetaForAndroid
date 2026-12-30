package com.github.kr328.clash.design.adapter

import androidx.recyclerview.widget.RecyclerView

/**
 * On a distant tap put the actual source holder next to the destination for one
 * transition. Stable IDs keep the nested grid and its viewport with its group.
 * The selected position, callbacks, updates and model indices always use real IDs.
 */
abstract class SlidingPageAdapter<VH : RecyclerView.ViewHolder> : RecyclerView.Adapter<VH>() {
    private var source = -1
    private var slot = -1

    init { setHasStableIds(true) }

    private fun page(position: Int) = when (position) {
        source -> slot
        slot -> source
        else -> position
    }

    final override fun getItemId(position: Int) = page(position).toLong()

    final override fun onBindViewHolder(holder: VH, position: Int) = bindPage(holder, page(position))

    protected abstract fun bindPage(holder: VH, position: Int)

    internal fun placeSource(index: Int, adjacent: Int) {
        if (index == adjacent) return
        source = index
        slot = adjacent
        notifyDataSetChanged()
    }

    internal fun restoreOrder() {
        if (slot < 0) return
        source = -1
        slot = -1
        notifyDataSetChanged()
    }
}

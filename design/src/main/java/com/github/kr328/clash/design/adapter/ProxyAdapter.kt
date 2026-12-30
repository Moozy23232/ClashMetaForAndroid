package com.github.kr328.clash.design.adapter

import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState

class ProxyAdapter(
    private val config: ProxyViewConfig,
    private val clicked: (String) -> Unit,
    private val delayClicked: (String) -> Unit = {},
) : RecyclerView.Adapter<ProxyAdapter.Holder>() {
    class Holder(val view: ProxyView) : RecyclerView.ViewHolder(view)

    var selectable: Boolean = false
    var states: List<ProxyViewState> = emptyList()

    // One-shot entrance per position; recycled/scrolled items do not re-animate.
    private val enteredPositions = mutableSetOf<Int>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ProxyView(config.context, config))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val current = states[position]

        holder.view.apply {
            state = current

            setOnClickListener {
                clicked(current.proxy.name)
            }

            onDelayClick = {
                delayClicked(current.proxy.name)
            }

            val isSelector = selectable

            isFocusable = isSelector
            isClickable = isSelector

            current.update(true)

            if (enteredPositions.add(position)) {
                val rise = 14f * holder.view.resources.displayMetrics.density
                holder.view.alpha = 0f
                holder.view.translationY = rise
                holder.view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay((position % 12) * 25L)
                    .setDuration(280)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                holder.view.animate().cancel()
                holder.view.alpha = 1f
                holder.view.translationY = 0f
            }
        }
    }

    fun markNodeTesting(name: String) {
        states.firstOrNull { it.proxy.name == name }?.testing = true
    }

    override fun getItemCount(): Int {
        return states.size
    }
}

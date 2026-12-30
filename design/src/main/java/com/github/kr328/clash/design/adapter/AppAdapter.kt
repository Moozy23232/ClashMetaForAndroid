package com.github.kr328.clash.design.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.AppInfo

/** Only the bound package name owns selection. A recycled row holds no checkbox state. */
internal class AppAdapter(
    private val selected: MutableSet<String>,
    private val canSelect: () -> Boolean,
    private val changed: () -> Unit,
) : RecyclerView.Adapter<AppAdapter.Holder>() {
    var apps: List<AppInfo> = emptyList()
        private set

    private object Selection

    fun refreshSelection() {
        notifyItemRangeChanged(0, itemCount, Selection)
    }

    fun submit(value: List<AppInfo>) {
        apps = value
        notifyDataSetChanged()
    }

    inner class Holder(root: View) : RecyclerView.ViewHolder(root) {
        val icon = checkNotNull(root.findViewById<ImageView>(R.id.icon_view))
        val title = checkNotNull(root.findViewById<TextView>(R.id.title_view))
        val name = checkNotNull(root.findViewById<TextView>(R.id.app_package))
        private val mark = checkNotNull(root.findViewById<ImageView>(R.id.switch_view))

        var boundPackage = ""

        fun check(checked: Boolean) {
            if (itemView.isActivated == checked) return
            itemView.isActivated = checked
            mark.setBackgroundResource(if (checked) R.drawable.bg_dash_check_on else R.drawable.bg_dash_check_off)
            mark.setImageResource(if (checked) R.drawable.ic_dash_check else 0)
        }

        init {
            root.setOnClickListener {
                if (!canSelect()) return@setOnClickListener
                val key = apps.getOrNull(bindingAdapterPosition)?.packageName ?: return@setOnClickListener
                if (key != boundPackage) return@setOnClickListener
                if (!selected.add(key)) selected.remove(key)
                check(key in selected)
                changed()
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.adapter_app, parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps[position]
        holder.boundPackage = app.packageName
        holder.icon.setImageDrawable(app.icon)
        holder.title.text = app.label
        holder.name.text = app.packageName
        holder.check(app.packageName in selected)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        val key = apps[position].packageName
        if (payloads.isNotEmpty() && payloads.all { it === Selection } && holder.boundPackage == key) {
            holder.check(key in selected)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun getItemCount() = apps.size
}

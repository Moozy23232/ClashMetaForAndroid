package com.github.kr328.clash.design.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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

    fun submit(value: List<AppInfo>) {
        apps = value
        notifyDataSetChanged()
    }

    inner class Holder(root: View) : RecyclerView.ViewHolder(root) {
        val icon = checkNotNull(root.findViewById<ImageView>(R.id.icon_view))
        val title = checkNotNull(root.findViewById<TextView>(R.id.title_view))
        val name = checkNotNull(root.findViewById<TextView>(R.id.app_package))
        private val mark = checkNotNull(root.findViewById<ImageView>(R.id.switch_view))

        fun check(checked: Boolean) {
            mark.setBackgroundResource(if (checked) R.drawable.bg_dash_check_on else R.drawable.bg_dash_check_off)
            mark.setImageResource(if (checked) R.drawable.ic_dash_check else 0)
        }

        init {
            root.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.CheckBox"
                    info.isCheckable = true
                    info.isChecked = name.text.toString() in selected
                }
            }
            root.setOnClickListener {
                if (!canSelect()) return@setOnClickListener
                val key = apps.getOrNull(bindingAdapterPosition)?.packageName ?: return@setOnClickListener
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
        holder.icon.setImageDrawable(app.icon)
        holder.title.text = app.label
        holder.name.text = app.packageName
        holder.check(app.packageName in selected)
    }

    override fun getItemCount() = apps.size
}

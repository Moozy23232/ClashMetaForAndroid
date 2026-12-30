package com.github.kr328.clash.design.adapter

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.File
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.toBytesString

internal class FileAdapter(
    private val context: Context,
    private val open: (File) -> Unit,
    private val more: (File) -> Unit,
    private val hasActions: (File) -> Boolean,
) : RecyclerView.Adapter<FileAdapter.Holder>() {
    private val attached = mutableSetOf<Holder>()
    var files: List<File> = emptyList()

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon = checkNotNull(view.findViewById<ImageView>(R.id.icon_view))
        private val title = checkNotNull(view.findViewById<TextView>(R.id.title_view))
        private val summary = checkNotNull(view.findViewById<TextView>(R.id.summary_view))
        val menu = checkNotNull(view.findViewById<View>(R.id.menu_view))
        private val separator = view.resources.configuration.run {
            if (screenWidthDp < 290 * fontScale) "\n" else "  ·  "
        }
        lateinit var file: File
            private set
        private var size = ""

        fun bind(item: File) {
            file = item
            title.text = item.name
            icon.setImageResource(if (item.isDirectory) R.drawable.ic_outline_folder else R.drawable.ic_outline_article)
            menu.contentDescription = itemView.context.getString(R.string.more) + " " + item.name
            summary.visibility = if (item.isDirectory) View.GONE else View.VISIBLE
            size = if (item.isDirectory) "" else item.size.toBytesString()
            updateElapsed(System.currentTimeMillis())
        }

        fun updateElapsed(now: Long) {
            if (file.isDirectory) return
            val age = if (file.lastModified > 0L) {
                (now - file.lastModified).elapsedIntervalString(itemView.context)
            } else "—"
            val text = "$size$separator$age"
            if (summary.text != text) summary.text = text
        }
    }

    fun updateElapsed() {
        val now = System.currentTimeMillis()
        for (holder in attached) holder.updateElapsed(now)
    }

    fun updateActions() {
        for (holder in attached) bindAction(holder)
    }

    private fun bindAction(holder: Holder) {
        holder.menu.visibility = if (hasActions(holder.file)) View.VISIBLE else View.GONE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(context.layoutInflater.inflate(R.layout.adapter_file, parent, false)).also { holder ->
            holder.itemView.setOnClickListener { files.getOrNull(holder.bindingAdapterPosition)?.let(open) }
            holder.menu.setOnClickListener { files.getOrNull(holder.bindingAdapterPosition)?.let(more) }
        }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(files[position])
        bindAction(holder)
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        attached.add(holder)
        holder.updateElapsed(System.currentTimeMillis())
        bindAction(holder)
    }

    override fun onViewDetachedFromWindow(holder: Holder) {
        attached.remove(holder)
    }

    override fun getItemCount() = files.size
}

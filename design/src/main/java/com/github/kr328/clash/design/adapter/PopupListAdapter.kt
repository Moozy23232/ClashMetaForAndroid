package com.github.kr328.clash.design.adapter

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor

class PopupListAdapter(
    private val context: Context,
    private val texts: List<CharSequence>,
    private val selected: Int,
) : BaseAdapter() {
    private val colorPrimary = context.resolveThemedColor(R.attr.dashAccentSoft)
    private val colorOnPrimary = context.resolveThemedColor(R.attr.dashTextPrimary)
    private val colorControlNormal = context.resolveThemedColor(com.google.android.material.R.attr.colorControlNormal)

    override fun getCount(): Int {
        return texts.size
    }

    override fun getItem(position: Int): Any {
        return texts[position]
    }

    override fun getItemId(position: Int): Long {
        return texts[position].hashCode().toLong()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: context.layoutInflater
            .inflate(android.R.layout.simple_list_item_1, parent, false)

        val text = checkNotNull(view.findViewById<TextView>(android.R.id.text1))

        text.text = texts[position]

        text.background = if (position == selected) GradientDrawable().apply {
            setColor(colorPrimary)
            cornerRadius = 16f * context.resources.displayMetrics.density
        } else null
        text.setTextColor(if (position == selected) colorOnPrimary else colorControlNormal)
        text.isSelected = position == selected

        return view
    }
}
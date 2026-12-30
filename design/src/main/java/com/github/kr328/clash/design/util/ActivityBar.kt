package com.github.kr328.clash.design.util

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.view.ActivityBarLayout

fun ActivityBarLayout.applyFrom(context: Context) {
    if (context is Activity) {
        findViewById<ImageView>(R.id.activity_bar_close_view)?.apply {
            setOnClickListener {
                context.onBackPressed()
            }
        }
        findViewById<TextView>(R.id.activity_bar_title_view)?.apply {
            text = context.title
        }
    }
}

/** Embedded as a shell tab page: fixed title, no back arrow. */
fun ActivityBarLayout.applyTabTitle(context: Context, titleRes: Int) {
    findViewById<ImageView>(R.id.activity_bar_close_view)?.visibility = View.GONE
    findViewById<TextView>(R.id.activity_bar_title_view)?.apply {
        text = context.getString(titleRes)
        setPaddingRelative(
            (20 * resources.displayMetrics.density).toInt(),
            paddingTop, paddingEnd, paddingBottom
        )
    }
}
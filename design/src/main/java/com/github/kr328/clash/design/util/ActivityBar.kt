package com.github.kr328.clash.design.util

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.view.ActivityBarLayout

/** A scrolling label must not show through the title or a toolbar action. */
fun View.applyDashHeaderScrim() {
    val bg = context.resolveThemedColor(R.attr.dashBackground)
    elevation = 0f
    if (this is ActivityBarLayout) {
        setBackgroundColor(bg)
        return
    }
    // The dashboard has its own taller header and keeps its existing fade.
    background = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            Color.argb(250, Color.red(bg), Color.green(bg), Color.blue(bg)),
            Color.argb(242, Color.red(bg), Color.green(bg), Color.blue(bg)),
            Color.argb(228, Color.red(bg), Color.green(bg), Color.blue(bg)),
            Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg))
        )
    )
}

fun ActivityBarLayout.applyFrom(context: Context) {
    applyDashHeaderScrim()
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
    applyDashHeaderScrim()
    findViewById<ImageView>(R.id.activity_bar_close_view)?.visibility = View.GONE
    findViewById<TextView>(R.id.activity_bar_title_view)?.apply {
        text = context.getString(titleRes)
        setPaddingRelative(
            (20 * resources.displayMetrics.density).toInt(),
            paddingTop, paddingEnd, paddingBottom
        )
    }
}

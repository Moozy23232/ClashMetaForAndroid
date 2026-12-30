package com.github.kr328.clash.design.util

import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.view.ActivityBarLayout
import com.github.kr328.clash.design.view.ObservableScrollView

// The header is a transparent scrim (FlClash style); a rectangular
// elevation shadow under it would look wrong, so these bindings now
// only keep the bar flat. Kept for existing call sites.
fun RecyclerView.bindAppBarElevation(activityBar: ActivityBarLayout) {
    activityBar.elevation = 0f
}

fun ObservableScrollView.bindAppBarElevation(activityBar: ActivityBarLayout) {
    activityBar.elevation = 0f
}

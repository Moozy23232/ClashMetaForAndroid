package com.github.kr328.clash.design.util

import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.view.ActivityBarLayout
import com.github.kr328.clash.design.view.ObservableScrollView

// Fixed toolbar surfaces do not need scroll listeners or raised shadows.
fun RecyclerView.bindAppBarElevation(activityBar: ActivityBarLayout) {
    activityBar.elevation = 0f
}

fun ObservableScrollView.bindAppBarElevation(activityBar: ActivityBarLayout) {
    activityBar.elevation = 0f
}

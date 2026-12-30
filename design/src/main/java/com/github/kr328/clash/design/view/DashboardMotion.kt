package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.R

/** A single visibility gate for the status card. The rest of the dashboard has no idle clock. */
internal class DashboardMotion(private val card: StatusCardLayout) : RecyclerView.OnScrollListener() {
    private val owner = generateSequence<Context>(card.context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<LifecycleOwner>().firstOrNull()?.lifecycle
    private val events = LifecycleEventObserver { _, _ -> sync() }
    private val settings = card.context.contentResolver
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = sync()
    }
    private val power by lazy { checkNotNull(card.findViewById<StatusPowerButton>(R.id.power_button)) }
    private val flag by lazy { checkNotNull(card.findViewById<ExitFlag>(R.id.exit_probe_refresh)) }
    private val bounds = Rect()
    private var board: DashboardList? = null
    private var attached = false
    private var watching = false
    private var scale = 0f

    fun attach() {
        attached = true
        var p = card.parent
        while (p != null && p !is DashboardList) p = p.parent
        board = p as? DashboardList
        board?.addOnScrollListener(this)
        owner?.addObserver(events)
        sync()
    }

    fun detach() {
        attached = false
        board?.removeOnScrollListener(this)
        board = null
        owner?.removeObserver(events)
        sync()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateVisibility()

    fun sync() {
        val active = attached && board?.pageSelected != false && card.windowVisibility == View.VISIBLE &&
            card.isShown && owner?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false
        if (active != watching) {
            if (active) settings.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer
            ) else settings.unregisterContentObserver(observer)
            watching = active
        }
        scale = if (!active || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) 0f
            else Settings.Global.getFloat(settings, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        updateVisibility()
    }

    fun updateVisibility() {
        power.motionScale = if (scale > 0f && power.getLocalVisibleRect(bounds)) scale else 0f
        flag.motionEnabled = scale > 0f && flag.isShown && flag.getLocalVisibleRect(bounds)
    }
}

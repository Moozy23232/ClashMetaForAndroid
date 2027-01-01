package com.github.kr328.clash.design.view

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.github.kr328.clash.common.compat.registerReceiverCompat
import kotlin.math.PI
import kotlin.math.sin

/** One clock for attached editor cards. A held row belongs to ItemTouchHelper. */
internal class DashboardSway(private val list: DashboardList) {
    private val lifecycle = generateSequence<Context>(list.context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<LifecycleOwner>().firstOrNull()?.lifecycle
    private val events = LifecycleEventObserver { _, _ -> sync() }
    private var attached = false
    private var watching = false
    private var editing = false
    private val settings = list.context.contentResolver
    private val powerManager = list.context.getSystemService(PowerManager::class.java)
    private val scaleChanged = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = sync()
    }
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = sync()
    }
    private val powerFilter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 5120L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { applyPhase(it.animatedFraction) }
    }

    fun attach() {
        attached = true
        lifecycle?.addObserver(events)
        sync()
    }

    fun detach() {
        attached = false
        lifecycle?.removeObserver(events)
        sync()
    }

    fun edit(value: Boolean) {
        editing = value
        sync()
    }

    fun sync() {
        val active = attached && editing && list.pageSelected && !list.occluded &&
            list.windowVisibility == View.VISIBLE &&
            lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false
        if (active != watching) {
            if (active) {
                settings.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, scaleChanged)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    list.context.registerReceiver(powerReceiver, powerFilter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    list.context.registerReceiverCompat(powerReceiver, powerFilter)
                }
            } else {
                settings.unregisterContentObserver(scaleChanged)
                runCatching { list.context.unregisterReceiver(powerReceiver) }
            }
            watching = active
        }
        if (active && animationsEnabled()) {
            if (!clock.isStarted) clock.start()
        } else {
            clock.cancel()
            for (i in 0 until list.childCount) (list.getChildAt(i) as? SwayRow)?.resetPose()
        }
    }

    private fun animationsEnabled(): Boolean {
        if (powerManager?.isPowerSaveMode == true) return false
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return false
        return Settings.Global.getFloat(settings, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

    private fun applyPhase(fraction: Float) {
        val angle = fraction * (2 * PI)
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as? SwayRow ?: continue
            if (row.bottom > 0 && row.top < list.height) row.sway(angle)
        }
    }
}

/** Transform the card, edit shield and badge together inside the untouched drag target. */
internal class SwayRow(context: Context, private val content: View) : android.widget.FrameLayout(context) {
    private val density = resources.displayMetrics.density
    var seed = -1
        set(value) {
            field = value
            resetPose()
        }
    var held = false
        set(value) {
            field = value
            if (value) resetPose()
        }

    init {
        clipChildren = false
        addView(content, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun resetPose() {
        content.rotation = 0f
        content.translationX = 0f
        content.translationY = 0f
    }

    fun sway(angle: Double) {
        if (held || seed < 0 || width <= 0) return
        // FlClash dashboard/edit.dart and flow.dart (3bd22c4). Cap corner travel on wide or tall cards.
        val strength = minOf(1.0, 380.0 * density / maxOf(width, height))
        val phase = seed * 1.7
        content.rotation = Math.toDegrees(0.0075 * sin(20 * angle + phase) * strength).toFloat()
        content.translationX = (0.1 * density * sin(19 * angle + 2 * phase) * strength).toFloat()
        content.translationY = (0.1 * density * sin(18 * angle + 3 * phase) * strength).toFloat()
    }
}

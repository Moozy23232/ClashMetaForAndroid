package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.os.SystemClock
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import java.util.Locale

/** Only the service observer can confirm a new power state. */
internal class DashboardStatus(
    val root: View,
    toggle: () -> Unit,
    refresh: () -> Unit,
    details: () -> Unit,
) {
    private fun <T : View> child(id: Int): T = checkNotNull(root.findViewById<T>(id))
    private val context = root.context
    private val status = child<TextView>(R.id.service_status)
    private val action = child<TextView>(R.id.power_action)
    private val power = child<ImageButton>(R.id.power_button)
    private val duration = child<TextView>(R.id.running_duration)
    private val profile = child<TextView>(R.id.active_profile_name)
    private val row = child<View>(R.id.exit_probe_row)
    private val title = child<TextView>(R.id.exit_probe_title)
    private val badges = child<LinearLayout>(R.id.exit_probe_badges)
    private val type = child<TextView>(R.id.exit_probe_type)
    private val quality = child<TextView>(R.id.exit_probe_quality)
    private val org = child<TextView>(R.id.exit_probe_org)

    private val exitControls = child<View>(R.id.exit_controls)
    private var showExit = true
    private var showDuration = true
    private var hasResult = false
    private var startTime: Long? = null

    fun setVisibility(exit: Boolean, elapsed: Boolean) {
        showExit = exit
        showDuration = elapsed
        exitControls.visibility = if (showExit) View.VISIBLE else View.GONE
        badges.visibility = if (showExit && hasResult) View.VISIBLE else View.GONE
        setDuration(startTime)
    }

    private var running = false
    var pendingTarget: Boolean? = null
        private set

    init {
        power.setOnClickListener {
            if (power.isEnabled && pendingTarget == null) {
                pendingTarget = !running
                renderPower()
                toggle()
            }
        }
        row.setOnClickListener { if (row.isEnabled) refresh() }
        // The result still refreshes on tap. The row announces its complete description.
        badges.setOnClickListener { row.performClick() }
        badges.isFocusable = false
        child<View>(R.id.exit_probe_info).setOnClickListener { details() }
    }

    fun setProfile(name: String?) {
        profile.text = name ?: context.getString(R.string.not_selected)
    }

    fun setRunning(value: Boolean, finished: Boolean = false) {
        running = value
        if (finished || pendingTarget == value) pendingTarget = null
        renderPower()
    }

    @Suppress("DEPRECATION")
    private fun renderPower() {
        val pending = pendingTarget != null
        val label = when (pendingTarget) {
            true -> R.string.dash_starting
            false -> R.string.dash_stopping
            null -> if (running) R.string.running else R.string.stopped
        }
        status.setText(label)
        val active = running && !pending
        status.setBackgroundResource(if (active) R.drawable.bg_dash_pill_running else R.drawable.bg_dash_chip_unselected)
        status.setTextColor(if (active) context.resources.getColor(R.color.dash_pill_running_text)
            else context.resolveThemedColor(R.attr.dashTextPrimary))
        power.setBackgroundResource(if (running) R.drawable.bg_dash_power_on else R.drawable.bg_dash_power_off)
        power.setColorFilter(if (running) context.resolveThemedColor(R.attr.dashAccent)
            else context.resources.getColor(R.color.material_on_coral))
        power.contentDescription = context.getString(when {
            pending -> label
            running -> R.string.dash_tap_to_stop
            else -> R.string.tap_to_start
        })
        power.isEnabled = !pending
        power.alpha = if (pending) 0.55f else 1f
        action.setText(if (running) R.string.dash_stop else R.string.dash_start)
        action.visibility = if (pending) View.INVISIBLE else View.VISIBLE
    }

    fun setDuration(startedAt: Long?) {
        startTime = startedAt
        duration.visibility = if (startedAt == null || !showDuration) View.GONE else View.VISIBLE
        if (startedAt == null || !showDuration) return
        val s = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0) / 1000
        val time = String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
        duration.text = context.getString(R.string.exit_runtime, time)
    }

    fun setExit(
        address: String, checking: Boolean, networkType: String?,
        rating: String?, organization: String?, score: Int?,
    ) {
        title.text = address
        row.isEnabled = !checking
        row.contentDescription = listOfNotNull(
            address, networkType, rating, organization,
            context.getString(R.string.exit_probe_refresh).takeIf { networkType != null }
        ).joinToString(", ")
        hasResult = networkType != null
        badges.visibility = if (!showExit || !hasResult) View.GONE else View.VISIBLE
        type.text = networkType
        quality.text = rating
        org.text = organization
        if (networkType == null) return
        val tone = when {
            score == null -> R.attr.dashTextSecondary
            score >= 80 -> R.attr.dashDelayGood
            score >= 50 -> R.attr.dashDelayWarn
            else -> R.attr.dashDelayBad
        }
        quality.background = GradientDrawable().apply {
            setColor((context.resolveThemedColor(tone) and 0x00FFFFFF) or 0x30000000)
            cornerRadius = 16f * context.resources.displayMetrics.density
        }
    }
}

/** Reflow before measuring, including the first result and split-screen resizes. */
class ExitBadgeLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val tags by lazy { checkNotNull(findViewById<LinearLayout>(R.id.exit_probe_tags)) }
    private val type by lazy { checkNotNull(findViewById<TextView>(R.id.exit_probe_type)) }
    private val quality by lazy { checkNotNull(findViewById<TextView>(R.id.exit_probe_quality)) }
    private val org by lazy { checkNotNull(findViewById<TextView>(R.id.exit_probe_org)) }

    private fun TextView.naturalWidth(): Int =
        paint.measureText(text.toString()).toInt() + 1 + paddingLeft + paddingRight +
            (layoutParams as LayoutParams).marginEnd

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val required = type.naturalWidth() + quality.naturalWidth()
        tags.orientation = if (required > available) VERTICAL else HORIZONTAL
        orientation = if (required + 6 * org.textSize > available) VERTICAL else HORIZONTAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

package com.github.kr328.clash.design.view

import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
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
    private fun <T : View> child(id: Int) = checkNotNull(root.findViewById<T>(id))
    private val context = root.context
    private val status = child<TextView>(R.id.service_status)
    private val power = child<StatusPowerButton>(R.id.power_button)
    private val duration = child<TextView>(R.id.running_duration)
    private val row = child<View>(R.id.exit_probe_row)
    private val flag = child<ExitFlag>(R.id.exit_probe_refresh)
    private val info = child<View>(R.id.exit_probe_info)
    private val title = child<StatusField>(R.id.exit_probe_title)
    private val type = child<TextView>(R.id.exit_probe_type)
    private val quality = child<TextView>(R.id.exit_probe_quality)
    private val route = child<TextView>(R.id.exit_probe_scope)
    private val org = child<StatusField>(R.id.exit_probe_org)
    private var startTime: Long? = null
    private var displayedSeconds = Long.MIN_VALUE
    private var powerLabel = 0
    private var exitDisplay: ExitDisplay? = null

    // Include the accessibility scope and held artwork, even when the visible text is equal.
    private data class ExitDisplay(
        val running: Boolean, val address: String, val checking: Boolean, val type: String?,
        val rating: String?, val organization: String?, val score: Int?, val country: String?,
        val holdCountry: Boolean, val routeLabel: String?,
    )

    private val dot = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(context.resolveThemedColor(R.attr.dashOnSuccessFill))
        setBounds(0, 0, context.dp(5), context.dp(5))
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
        info.setOnClickListener { details() }
    }

    fun setVisibility(exit: Boolean, elapsed: Boolean) {
        fun show(id: Int, value: Boolean) {
            child<View>(id).visibility = if (value) View.VISIBLE else View.GONE
        }
        show(R.id.exit_controls, exit)
        show(R.id.exit_probe_badges, exit)
        show(R.id.org_column, exit)
        show(R.id.running_duration, elapsed)
        show(R.id.uptime_column, elapsed)
        show(R.id.status_metrics, elapsed || exit)
        setDuration(startTime)
    }

    fun setRunning(value: Boolean, finished: Boolean = false) {
        running = value
        if (finished || pendingTarget == value) pendingTarget = null
        renderPower()
        setDuration(startTime)
    }

    private fun TextView.pill(color: Int) {
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = context.dp(16).toFloat()
        }
    }

    private fun renderPower() {
        val pending = pendingTarget != null
        val label = when (pendingTarget) {
            true -> R.string.dash_starting
            false -> R.string.dash_stopping
            null -> if (running) R.string.running else R.string.widget_idle
        }
        if (powerLabel == label) return
        powerLabel = label
        status.setText(label)
        val active = running && !pending
        status.compoundDrawablePadding = context.dp(4)
        status.setCompoundDrawablesRelative(if (active) dot else null, null, null, null)
        status.pill(context.resolveThemedColor(if (active) R.attr.dashSuccessFill else R.attr.dashCardInner))
        status.setTextColor(context.resolveThemedColor(if (active) R.attr.dashOnSuccessFill
            else R.attr.dashTextSecondary))
        title.setTextColor(context.resolveThemedColor(
            if (running) R.attr.dashTextPrimary else R.attr.dashTextSecondary))
        power.setRunning(running)
        power.contentDescription = context.getString(when {
            pending -> label
            running -> R.string.dash_tap_to_stop
            else -> R.string.tap_to_start
        })
        power.isEnabled = !pending
        power.alpha = if (pending) 0.55f else 1f
    }

    fun setDuration(startedAt: Long?) {
        startTime = startedAt
        if (duration.visibility != View.VISIBLE) return
        val seconds = if (!running || startedAt == null) -1L
            else (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0) / 1000
        if (seconds == displayedSeconds) return
        displayedSeconds = seconds
        duration.text = if (seconds < 0L) "—" else String.format(
            Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60
        )
    }

    fun setExit(
        address: String, checking: Boolean, networkType: String?, rating: String?,
        organization: String?, score: Int?, country: String? = null, holdCountry: Boolean = false,
        routeLabel: String? = null,
    ) {
        val next = ExitDisplay(running, address, checking, networkType, rating, organization,
            score, country, holdCountry, routeLabel)
        if (exitDisplay == next) return
        exitDisplay = next
        row.isEnabled = !checking
        row.contentDescription = if (checking) address else listOfNotNull(
            country, context.getString(R.string.exit_probe_refresh)
        ).joinToString(", ")
        route.text = routeLabel ?: context.getString(R.string.widget_org)
        val scope = if (networkType == null) null else routeLabel ?: context.getString(
            if (running) R.string.exit_probe_scope_vpn else R.string.exit_probe_scope_system)
        info.contentDescription = listOfNotNull(scope, address, networkType, rating,
            organization, context.getString(R.string.exit_probe_settings)).joinToString(", ")
        flag.setCountry(country, checking, holdCountry)
        title.loading = checking
        title.text = address
        type.text = if (checking) "" else networkType ?: "—"
        quality.text = if (checking) "" else rating ?: "—"
        org.loading = checking
        org.text = organization ?: "—"
        val tone = when {
            score == null -> R.attr.dashCardInner
            score >= 80 -> R.attr.dashDelayGood
            score >= 50 -> R.attr.dashDelayWarn
            else -> R.attr.dashDelayBad
        }
        val color = context.resolveThemedColor(tone)
        val good = score != null && score >= 80
        quality.pill(when {
            good -> context.resolveThemedColor(R.attr.dashSuccessFill)
            score == null -> color
            else -> (color and 0x00FFFFFF) or 0x33000000
        })
        quality.setTextColor(context.resolveThemedColor(if (good) R.attr.dashOnSuccessFill else R.attr.dashTextPrimary))
    }
}

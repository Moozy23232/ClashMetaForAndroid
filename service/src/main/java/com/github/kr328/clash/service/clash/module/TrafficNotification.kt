package com.github.kr328.clash.service.clash.module

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.service.R
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.select
import java.util.Locale

/** This gate controls optional traffic samples only. Foreground service startup is unconditional. */
internal fun Context.canShowTraffic(): Boolean {
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    ) return false
    val manager = NotificationManagerCompat.from(this)
    if (!manager.areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT < 26) return true
    val channel = manager.getNotificationChannel(StaticNotificationModule.CHANNEL_ID) ?: return false
    return channel.importance != NotificationManager.IMPORTANCE_NONE
}

internal class TrafficNotification(
    private val context: Context,
    private val interactive: () -> Boolean,
    private val visible: () -> Boolean,
    private val now: () -> Long,
    private val total: () -> Long,
    private val post: (String, String, String) -> Unit,
) {
    private var profile: String? = null
    private var previous: Content? = null
    private data class Content(val title: String, val speed: String, val totals: String)

    // Inputs for the last successful render. A tick still verifies visibility
    // and samples both counters, including when notification text is unchanged.
    private var lastSpeed = 0L
    private var lastSum = 0L
    private var lastLocale: Locale? = null
    private var lastConfiguration: Configuration? = null

    var active = false
        private set

    suspend fun collect(
        visibility: ReceiveChannel<*>,
        profiles: ReceiveChannel<*>,
        ticks: ReceiveChannel<Long>,
        currentTitle: () -> String,
        watchIdle: () -> Deferred<Unit>?,
    ) {
        while (true) {
            val wake = if (active && lastSpeed == 0L) watchIdle() else null
            try {
                // Arm before reading. Even if traffic starts and settles while
                // this coroutine is paused, the displayed totals cannot go stale.
                if (wake != null) {
                    tick()
                    if (!active) wake.cancel()
                }
                select<Unit> {
                    visibility.onReceive { sync() }
                    profiles.onReceive { loaded(currentTitle()) }
                    if (active) {
                        if (wake != null) wake.onAwait { /* Recheck the clock and visibility. */ }
                        else ticks.onReceive { tick() }
                    }
                }
            } finally {
                wake?.cancel()
            }
        }
    }

    fun loaded(title: String) {
        profile = title
        sync()
    }

    fun sync() {
        val ready = profile != null && interactive()
        active = ready && visible()
        if (ready && !active) previous = null
    }

    fun tick() {
        if (!active) return
        // Also cover systems which do not send channel change broadcasts. Once blocked
        // do not consume the rendezvous ticker until a visibility/profile event wakes us.
        sync()
        if (!active) return
        val title = profile ?: return
        val speed = now()
        val sum = total()
        val locale = Locale.getDefault()
        val configuration = context.resources.configuration
        val old = previous
        val sameFormat = old != null && locale == lastLocale && configuration == lastConfiguration
        if (sameFormat && old?.title == title && speed == lastSpeed && sum == lastSum) return

        val display = Content(title,
            context.getString(R.string.clash_notification_content,
                "${speed.trafficUpload()}/s", "${speed.trafficDownload()}/s"),
            context.getString(R.string.status_totals, context.getString(
                R.string.clash_notification_content, sum.trafficUpload(), sum.trafficDownload()
            ))
        )
        try {
            if (display != old) post(display.title, display.speed, display.totals)
            previous = display
            lastSpeed = speed
            lastSum = sum
            lastLocale = locale
            if (!sameFormat) lastConfiguration = Configuration(configuration)
        } catch (_: SecurityException) {
            // A permission can be withdrawn between the visibility check and notify().
            previous = null
            active = false
        }
    }
}

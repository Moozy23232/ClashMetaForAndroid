package com.github.kr328.clash.service.clash.module

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.withClashIcon
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import java.util.concurrent.TimeUnit

class DynamicNotificationModule(service: Service) : Module<Unit>(service) {
    private val builder = NotificationCompat.Builder(service, StaticNotificationModule.CHANNEL_ID)
        .withClashIcon(service)
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setLocalOnly(true)
        .setSilent(true)
        .setColor(service.getColorCompat(R.color.color_clash))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                service,
                R.id.nf_clash_status,
                Intent().setComponent(Components.MAIN_ACTIVITY)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        )

    private val notificationManager = NotificationManagerCompat.from(service)
    private val bigTextStyle = NotificationCompat.BigTextStyle()

    override suspend fun run() = coroutineScope {
        val power = service.getSystemService<PowerManager>()
        val visibility = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 28) {
                addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
            }
        }
        val loaded = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_LOADED)
        }
        val visibilityGate = NotificationVisibilityGate(
            android.os.SystemClock::elapsedRealtime,
            service::canShowTraffic,
        )
        val status = TrafficNotification(
            context = service,
            interactive = { power?.isInteractive != false },
            visible = visibilityGate::get,
            now = { Clash.queryTrafficNow() },
            total = { Clash.queryTrafficTotal() },
        ) { title, speed, totals ->
            val notification = builder
                .setContentTitle(title)
                .setContentText(speed)
                .setSubText(totals)
                .setStyle(bigTextStyle.bigText("$speed\n$totals"))
                .build()
            notificationManager.notify(R.id.nf_clash_status, notification)
        }
        // A rendezvous sender waits without waking once per second while there is no receiver.
        val ticker = ticker(TimeUnit.SECONDS.toMillis(1))
        while (true) {
            select<Unit> {
                visibility.onReceive {
                    visibilityGate.invalidate()
                    status.sync()
                }
                loaded.onReceive {
                    visibilityGate.invalidate()
                    status.loaded(StatusProvider.currentProfile ?: service.getString(R.string.running))
                }
                if (status.active) ticker.onReceive { status.tick() }
            }
        }
    }
}

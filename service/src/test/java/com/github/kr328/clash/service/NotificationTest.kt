package com.github.kr328.clash.service

import android.Manifest
import android.app.Notification
import android.app.Service
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.core.app.NotificationCompat
import com.github.kr328.clash.service.clash.module.StaticNotificationModule
import com.github.kr328.clash.service.clash.module.TrafficNotification
import com.github.kr328.clash.service.clash.module.canShowTraffic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "en-mdpi")
class NotificationTest {
    private val app = RuntimeEnvironment.getApplication()
    private val context: Context = app
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val channel = StaticNotificationModule.CHANNEL_ID

    @Test fun idleWaitHoldsOffTheTickerAndIsReleasedOnEveryExit() = runBlocking {
        var screen = true
        var enabled = true
        var idle = true
        var speed = 0L
        var bytes = 0L
        var reads = 0
        var gates = 0
        var name = "First"
        val titles = mutableListOf<String>()
        val status = TrafficNotification(context, { screen }, { gates++; enabled },
            { reads++; speed }, { reads++; bytes }) { title, _, _ -> titles += title }
        val events = Channel<Unit>()
        val loaded = Channel<Unit>()
        val ticks = Channel<Long>()
        val waits = mutableListOf<CompletableDeferred<Unit>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            status.collect(events, loaded, ticks, { name }) {
                if (idle) CompletableDeferred<Unit>().also(waits::add) else null
            }
        }
        suspend fun signal(channel: Channel<Unit>) {
            assertTrue(channel.trySend(Unit).isSuccess)
            yield()
        }
        fun tick() = ticks.trySend(1L).isSuccess
        try {
            assertFalse(tick())
            signal(loaded)
            val before = gates
            repeat(3600) { assertFalse(tick()) }
            assertEquals(before, gates)
            assertEquals(2, reads)
            assertEquals(listOf(name), titles)
            assertTrue(waits.single().isActive)

            idle = false
            speed = 101
            bytes = 101
            waits.last().complete(Unit)
            yield()
            assertTrue(tick())
            yield()
            assertEquals(4, reads)
            assertEquals(2, titles.size)
            speed = 0
            idle = true
            assertTrue(tick())
            yield()
            assertFalse(tick())
            assertEquals(3, titles.size)
            val paused = waits.last()
            screen = false
            signal(events)
            assertTrue(paused.isCancelled)
            assertFalse(paused.complete(Unit))
            val stopped = reads
            name = "Second"
            signal(loaded)
            repeat(3600) { assertFalse(tick()) }
            assertEquals(stopped, reads)
            screen = true
            signal(events)
            assertEquals(name, titles.last())
            val current = waits.last()
            enabled = false
            signal(events)
            assertTrue(current.isCancelled)
            assertFalse(tick())
            enabled = true
            signal(events)
            assertTrue(waits.last().isActive)
        } finally {
            job.cancelAndJoin()
        }
        assertTrue(waits.none { it.isActive })
    }

    @Test fun idleArmRereadsTotalsAndBusyFallbackStaysOnTheExistingTicker() = runBlocking {
        val events = Channel<Unit>()
        val profiles = Channel<Unit>()
        val ticks = Channel<Long>()
        var bytes = 0L
        var canWatch = false
        val totals = mutableListOf<String>()
        val status = TrafficNotification(context, { true }, { true }, { 0L }, { bytes }) { _, _, sum ->
            totals += sum
        }
        var waiter: CompletableDeferred<Unit>? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            status.collect(events, profiles, ticks, { "Active" }) {
                if (!canWatch) null else {
                    // A burst can finish between the last read and acquiring the idle clock.
                    bytes = 123
                    CompletableDeferred<Unit>().also { waiter = it }
                }
            }
        }
        try {
            assertTrue(profiles.trySend(Unit).isSuccess)
            yield()
            repeat(3) {
                assertTrue(ticks.trySend(0L).isSuccess)
                yield()
            }
            assertEquals(1, totals.size)
            canWatch = true
            assertTrue(ticks.trySend(0L).isSuccess)
            yield()
            assertTrue(totals.last().contains("123 Bytes"))
            assertFalse(ticks.trySend(0L).isSuccess)
            assertTrue(waiter!!.isActive)
        } finally {
            job.cancelAndJoin()
        }
        assertTrue(waiter!!.isCancelled)
    }

    @Test fun trafficIsOnlyReadWhenReadyVisibleAndInteractive() {
        var screen = false
        var allowed = false
        var reads = 0
        var speed = (3L shl 32) or 5L
        var totals = (42L shl 32) or 123L
        val posts = mutableListOf<List<String>>()
        val status = TrafficNotification(context, { screen }, { allowed },
            { reads++; speed }, { reads++; totals }
        ) { title, rate, sum -> posts.add(listOf(title, rate, sum)) }
        status.sync()
        status.tick()
        status.loaded("Example A")
        repeat(10) { status.tick() }
        screen = true
        status.sync()
        repeat(10) { status.tick() }
        assertFalse(status.active)
        assertEquals(0, reads)
        allowed = true
        status.sync()
        repeat(2) { status.tick() }
        val first = posts.single()
        assertTrue(first[1].contains("3 Bytes/s↑"))
        assertTrue(first[1].contains("5 Bytes/s↓"))
        assertTrue(first[2].contains("42 Bytes↑"))
        assertTrue(first[2].contains("123 Bytes↓"))
        assertEquals(4, reads)
        screen = false
        status.sync()
        repeat(10) { status.tick() }
        assertEquals(4, reads)
        screen = true
        status.sync()
        status.tick()
        assertEquals(1, posts.size)
        status.loaded("Example B")
        status.tick()
        assertEquals("Example B", posts.last()[0])
        totals += 1
        status.tick()
        speed += 1
        status.tick()
        assertEquals(4, posts.size)
        val before = reads
        allowed = false
        repeat(10) { status.tick() }
        assertFalse(status.active)
        assertEquals(before, reads)
    }

    @Test fun aRevocationBetweenTheCheckAndPostStopsOptionalUpdates() {
        var posts = 0
        val status = TrafficNotification(context, { true }, { true }, { 0L }, { 0L }) { _, _, _ ->
            if (posts++ == 0) throw SecurityException()
        }
        status.loaded("Example")
        repeat(5) { status.tick() }
        assertEquals(1, posts)
        assertFalse(status.active)
        status.sync()
        status.tick()
        assertEquals(2, posts)
    }

    @Suppress("DEPRECATION")
    @Test fun identicalTrafficSkipsFormattingButStillChecksVisibilityAndSamples() {
        val counting = object : Resources(context.assets, context.resources.displayMetrics,
            Configuration(context.resources.configuration)) {
            var formats = 0
            override fun getString(id: Int, vararg formatArgs: Any): String {
                formats++
                return context.resources.getString(id, *formatArgs)
            }
        }
        val wrapped = object : ContextWrapper(context) {
            override fun getResources(): Resources = counting
        }
        var allowed = true
        var sum = 1024L
        var reads = 0
        val posts = mutableListOf<List<String>>()
        val status = TrafficNotification(wrapped, { true }, { allowed },
            { reads++; 0L }, { reads++; sum }
        ) { title, rate, total -> posts.add(listOf(title, rate, total)) }
        status.loaded("Example")
        repeat(3600) { status.tick() }
        assertEquals(7200, reads)
        assertEquals(3, counting.formats)
        assertEquals(1, posts.size)
        // These values render to the same two decimal places.
        sum++
        repeat(10) { status.tick() }
        assertEquals(6, counting.formats)
        assertEquals(1, posts.size)
        status.loaded("New profile")
        status.tick()
        assertEquals("New profile", posts.last().first())
        val before = reads
        allowed = false
        status.tick()
        assertFalse(status.active)
        assertEquals(before, reads)
        allowed = true
        status.sync()
        status.tick()
        assertEquals(3, posts.size)
    }

    @Test fun unchangedTrafficUsesCurrentResourceAndNumberLocales() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            var localized: Context = context
            val wrapped = object : ContextWrapper(context) {
                override fun getResources(): Resources = localized.resources
            }
            val totals = mutableListOf<String>()
            val status = TrafficNotification(wrapped, { true }, { true }, { 0L }, { 1536L }
            ) { _, _, total -> totals.add(total) }
            status.loaded("Example")
            status.tick()
            assertTrue(totals.single().contains("1.50 KiB"))
            Locale.setDefault(Locale.FRANCE)
            status.tick()
            assertEquals(2, totals.size)
            assertTrue(totals.last().contains("1,50 KiB"))
            val config = Configuration(context.resources.configuration)
            config.setLocale(Locale.SIMPLIFIED_CHINESE)
            localized = context.createConfigurationContext(config)
            status.tick()
            assertEquals(3, totals.size)
            assertTrue(totals.last().contains("累计"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun permissionRaceAfterAnEarlierPostInvalidatesThePreviousContent() {
        var attempts = 0
        var rate = 0L
        val status = TrafficNotification(context, { true }, { true }, { rate }, { 0L }) { _, _, _ ->
            if (++attempts == 2) throw SecurityException()
        }
        status.loaded("Example")
        status.tick()
        rate++
        status.tick()
        assertFalse(status.active)
        rate = 0L
        status.sync()
        status.tick()
        assertEquals(3, attempts)
    }

    class ForegroundService : Service() {
        override fun onBind(intent: android.content.Intent) = null
    }

    @Test fun loadingStillStartsForegroundWhenStatusIsBlocked() {
        manager.createNotificationChannel(NotificationChannel(channel, "Status", NotificationManager.IMPORTANCE_NONE))
        assertFalse(context.canShowTraffic())
        val controller = Robolectric.buildService(ForegroundService::class.java).create()
        try {
            val service = controller.get()
            StaticNotificationModule.notifyLoadingNotification(service)
            val shadow = shadowOf(service)
            assertEquals(R.id.nf_clash_status, shadow.lastForegroundNotificationId)
            assertTrue(shadow.isLastForegroundNotificationAttached)
            val notification = shadow.lastForegroundNotification
            assertEquals(channel, notification.channelId)
            assertEquals(Notification.CATEGORY_SERVICE, notification.category)
            assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertNotNull(notification.getLargeIcon())
        } finally {
            controller.destroy()
        }
    }

    @Test fun channelAndApplicationSettingsStayIndependent() {
        if (Build.VERSION.SDK_INT >= 33) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(context.canShowTraffic())
        StaticNotificationModule.createNotificationChannel(context)
        val status = manager.getNotificationChannel(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, status.importance)
        assertFalse(status.canShowBadge())
        assertTrue(context.canShowTraffic())
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(context.canShowTraffic())
        shadowOf(manager).setNotificationsEnabled(true)
        assertTrue(context.canShowTraffic())
        if (Build.VERSION.SDK_INT >= 33) {
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            assertFalse(context.canShowTraffic())
        }
    }

    @Test fun aBlockedStatusChannelDoesNotAffectProfileResults() {
        if (Build.VERSION.SDK_INT >= 33) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.createNotificationChannel(NotificationChannel(channel, "Status", NotificationManager.IMPORTANCE_NONE))
        manager.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        assertFalse(context.canShowTraffic())
        StaticNotificationModule.createNotificationChannel(context)
        assertFalse(context.canShowTraffic())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel("updates").importance)
    }

    @Test fun statusAndUpdatesUseTheSameCachedBrandAndMonochromeGlyph() {
        fun sample(id: String): Notification = NotificationCompat.Builder(context, id)
            .withClashIcon(context).setContentTitle("Example").build()
        val first = sample(channel)
        val second = sample("updates")
        assertEquals(R.drawable.ic_logo_service, first.smallIcon.resId)
        assertEquals(first.smallIcon.resId, second.smallIcon.resId)
        fun largeIcon(notification: Notification): Bitmap {
            val icon = checkNotNull(notification.getLargeIcon())
            return (icon.loadDrawable(context) as android.graphics.drawable.BitmapDrawable).bitmap
        }
        val bitmap: Bitmap = largeIcon(first)
        // Android may copy or downsample large icons when building a Notification.
        // Check the cached source by identity and the system-facing bitmaps by pixels.
        val cached = checkNotNull(NotificationArt.bitmap(context))
        assertSame(cached, NotificationArt.bitmap(context))
        assertTrue(bitmap.sameAs(largeIcon(second)))
        assertTrue(cached.width in 48..192 && cached.width == cached.height)
        assertTrue(bitmap.width in 1..cached.width && bitmap.width == bitmap.height)
        assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
        assertEquals(Color.rgb(240, 91, 77), bitmap.getPixel(bitmap.width / 2, 4))
        assertEquals(Color.rgb(255, 246, 231), bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
    }

    @Test fun failedUpdatesDoNotPublishSourceText() {
        val sample = "yaml: line 10: bad value in private-example"
        assertEquals(context.getString(R.string.update_notice_yaml_line, 10), context.profileFailureNotice(sample))
        assertEquals(context.getString(R.string.update_notice_yaml),
            context.profileFailureNotice("yaml: private-example"))
        assertEquals(context.getString(R.string.update_notice_timeout),
            context.profileFailureNotice("private-example deadline exceeded"))
        assertEquals(context.getString(R.string.update_notice_other),
            context.profileFailureNotice("unexpected response with private-example"))
    }
}

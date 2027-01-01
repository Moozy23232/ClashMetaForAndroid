package com.github.kr328.clash.service

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.importedDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35])
class ProfileReceiverTest {
    @Before fun setUp() {
        Global.init(RuntimeEnvironment.getApplication())
    }
    private fun profile(uuid: UUID, intervalMinutes: Long = 60) = Imported(
        uuid = uuid,
        name = "Test",
        type = Profile.Type.Url,
        source = "https://example.invalid/sub.yaml",
        interval = TimeUnit.MINUTES.toMillis(intervalMinutes),
        upload = 0L,
        download = 0L,
        total = 0L,
        expire = 0L,
        createdAt = 1L,
        ageSecretKey = null,
    )

    @Test fun missingConfigFileDoesNotScheduleImmediateAlarm() {
        val ctx = RuntimeEnvironment.getApplication()
        val alarm = shadowOf(ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
        val p = profile(UUID.randomUUID())
        val config = ctx.importedDir.resolve(p.uuid.toString()).resolve("config.yaml")
        if (config.exists()) config.delete()

        ProfileReceiver.scheduleNext(ctx, p)
        assertTrue("expected no alarm for missing config.yaml", alarm.scheduledAlarms.isEmpty())
    }

    @Test fun existingConfigFilesScheduleDistinctNonWakeupRtcAlarms() {
        val ctx = RuntimeEnvironment.getApplication()
        val alarm = shadowOf(ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
        val p1 = profile(UUID.randomUUID(), intervalMinutes = 60)
        val p2 = profile(UUID.randomUUID(), intervalMinutes = 120)
        val now = System.currentTimeMillis()
        for (p in listOf(p1, p2)) {
            val file = ctx.importedDir.resolve(p.uuid.toString()).resolve("config.yaml")
            file.parentFile!!.mkdirs()
            file.writeText("proxies: []\n")
            assertTrue(file.setLastModified(now - TimeUnit.MINUTES.toMillis(5)))
        }

        ProfileReceiver.scheduleNext(ctx, p1)
        ProfileReceiver.scheduleNext(ctx, p2)
        assertEquals(2, alarm.scheduledAlarms.size)
        for (scheduled in alarm.scheduledAlarms) {
            assertEquals(AlarmManager.RTC, scheduled.type)
            assertTrue(scheduled.triggerAtMs > now + TimeUnit.MINUTES.toMillis(50))
        }
        ProfileReceiver.cancelNext(ctx, p1)
        assertEquals(1, alarm.scheduledAlarms.size)
    }
}

package com.github.kr328.clash.service

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.util.uuid
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.processingDir
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    @Before
    fun setUp() {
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

    private val context: Application
        get() = RuntimeEnvironment.getApplication()
    private val alarms
        get() = shadowOf(context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)

    private fun assertDelay(minutes: Long, schedule: () -> Unit) {
        val delay = TimeUnit.MINUTES.toMillis(minutes)
        val before = System.currentTimeMillis()
        schedule()
        val after = System.currentTimeMillis()
        val alarm = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC, alarm.type)
        assertTrue(alarm.triggerAtMs in (before + delay)..(after + delay))
    }

    @Test
    fun missingDownloadBacksOffAndSuccessfulRefreshRestoresCadence() {
        val p = profile(UUID.randomUUID())
        val config = context.importedDir.resolve(p.uuid.toString()).resolve("config.yaml")
        assertEquals(0L, config.lastModified())
        assertDelay(15) { ProfileReceiver.scheduleNext(context, p) }
        assertDelay(15) { ProfileReceiver.scheduleRetry(context, p) }
        assertDelay(30) { ProfileReceiver.scheduleRetry(context, p) }
        // Boot/time broadcasts only reschedule. They must not double the delay.
        assertDelay(30) { ProfileReceiver.scheduleNext(context, p) }
        repeat(14) { assertDelay(60) { ProfileReceiver.scheduleRetry(context, p) } }

        config.parentFile!!.mkdirs()
        config.writeText("proxies: []\n")
        assertTrue(config.setLastModified(System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(5)))
        ProfileReceiver.scheduleNext(context, p)
        assertEquals(config.lastModified() + p.interval, alarms.scheduledAlarms.single().triggerAtMs)
        assertDelay(15) { ProfileReceiver.scheduleRetry(context, p) }
    }

    @Test
    fun recoveryStartsCleanAndRetainsExistingProviders() {
        val p = profile(UUID.randomUUID())
        val working = context.processingDir
        working.mkdirs()
        working.resolve("stale").writeText("old")

        ProfileProcessor.prepareUpdate(context, p)
        assertTrue(working.isDirectory)
        assertTrue(working.listFiles()!!.isEmpty())

        val file = context.importedDir.resolve(p.uuid.toString()).resolve("providers/local")
        file.parentFile!!.mkdirs()
        file.writeText("before")
        ProfileProcessor.prepareUpdate(context, p)
        assertEquals("before", working.resolve("providers/local").readText())
        assertEquals("before", file.readText())
    }

    @Test(expected = kotlin.io.NoSuchFileException::class)
    fun cannotRecreateLocalOnlyFiles() {
        val local = profile(UUID.randomUUID()).copy(type = Profile.Type.File, source = "")
        ProfileProcessor.prepareUpdate(context, local)
    }

    @Test
    fun disabledOrLocalProfilesDoNotKeepRecoveryAlarms() {
        val p = profile(UUID.randomUUID(), 20)
        for (disabled in listOf(
            p.copy(interval = 0),
            p.copy(interval = TimeUnit.MINUTES.toMillis(14)),
            p.copy(type = Profile.Type.File),
            p.copy(source = ""),
        )) {
            assertDelay(15) { ProfileReceiver.scheduleNext(context, p) }
            ProfileReceiver.scheduleNext(context, disabled)
            ProfileReceiver.scheduleRetry(context, disabled)
            assertTrue(alarms.scheduledAlarms.isEmpty())
        }
    }

    @Test
    fun manualRefreshStillTargetsTheRightProfileImmediately() {
        val p = profile(UUID.randomUUID(), 20)
        assertDelay(15) { ProfileReceiver.scheduleRetry(context, p) }
        assertDelay(20) { ProfileReceiver.scheduleRetry(context, p) }
        ProfileReceiver.schedule(context, p)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertEquals(p.uuid, shadowOf(context).broadcastIntents.last().uuid)
        ProfileReceiver.cancelNext(context, p)
        assertDelay(15) { ProfileReceiver.scheduleNext(context, p) }
    }

    @Test
    fun overdueExistingDownloadRemainsDue() {
        val p = profile(UUID.randomUUID())
        val config = context.importedDir.resolve(p.uuid.toString()).resolve("config.yaml")
        config.parentFile!!.mkdirs()
        config.writeText("proxies: []\n")
        assertTrue(config.setLastModified(System.currentTimeMillis() - p.interval - 60_000L))
        assertDelay(0) { ProfileReceiver.scheduleNext(context, p) }
    }

    @Test
    fun existingConfigFilesScheduleDistinctNonWakeupRtcAlarms() {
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

    @Test
    fun lateUpdateCannotRestoreDeletedProfileAlarm() = runBlocking {
        val p = profile(UUID.randomUUID())
        val dao = ImportedDao()
        dao.insert(p)
        try {
            assertEquals(p, ProfileReceiver.scheduleAfterUpdate(context, p.uuid, retry = true))
            assertEquals(1, alarms.scheduledAlarms.size)
            ProfileProcessor.delete(context, p.uuid)
            assertTrue(alarms.scheduledAlarms.isEmpty())

            for (retry in listOf(false, true)) {
                assertNull(ProfileReceiver.scheduleAfterUpdate(context, p.uuid, retry))
                assertTrue(alarms.scheduledAlarms.isEmpty())
            }
        } finally {
            dao.remove(p.uuid)
        }
        Unit
    }

    @Test
    fun lateUpdateReadsCurrentInterval() = runBlocking {
        val p = profile(UUID.randomUUID())
        val dao = ImportedDao()
        dao.insert(p)
        try {
            assertEquals(p, ProfileReceiver.scheduleAfterUpdate(context, p.uuid, retry = false))
            assertEquals(1, alarms.scheduledAlarms.size)
            val disabled = p.copy(interval = 0)
            dao.update(disabled)
            for (retry in listOf(true, false)) {
                assertEquals(disabled, ProfileReceiver.scheduleAfterUpdate(context, p.uuid, retry))
                assertTrue(alarms.scheduledAlarms.isEmpty())
            }
        } finally {
            dao.remove(p.uuid)
        }
        Unit
    }
}

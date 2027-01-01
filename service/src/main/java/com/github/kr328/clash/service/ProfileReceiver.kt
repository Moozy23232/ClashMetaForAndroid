package com.github.kr328.clash.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.importedDir
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ProfileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                Global.launch {
                    reset()

                    val service = Intent(Intents.ACTION_PROFILE_SCHEDULE_UPDATES)
                        .setComponent(ProfileWorker::class.componentName)

                    context.startForegroundServiceCompat(service)
                }
            }
            Intents.ACTION_PROFILE_REQUEST_UPDATE -> {
                val redirect = intent.setComponent(ProfileWorker::class.componentName)

                context.startForegroundServiceCompat(redirect)
            }
        }
    }

    companion object {
        private const val MAX_RETRY_SHIFT = 10
        private val RETRY_DELAY = TimeUnit.MINUTES.toMillis(15)
        private val failures = ConcurrentHashMap<UUID, Int>()

        private val lock = Mutex()
        private var initialized: Boolean = false

        suspend fun rescheduleAll(context: Context) = lock.withLock {
            if (initialized)
                return

            Log.i("Reschedule all profiles update")

            ImportedDao().queryAllUUIDs().forEach { uuid ->
                ProfileProcessor.scheduleIfImported(uuid) {
                    if (it.type != Profile.Type.File) scheduleNext(context, it)
                }
            }
            // A cancelled or failed partial scan must be retryable in this process.
            currentCoroutineContext().ensureActive()
            initialized = true
        }

        internal suspend fun scheduleAfterUpdate(context: Context, uuid: UUID, retry: Boolean): Imported? =
            withContext(NonCancellable) {
                ProfileProcessor.scheduleIfImported(uuid) {
                    if (retry) scheduleRetry(context, it) else scheduleNext(context, it)
                }
            }

        fun cancelNext(context: Context, imported: Imported) {
            failures.remove(imported.uuid)
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)
        }

        fun schedule(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)

            intent.send(context, 0, null)
        }

        fun scheduleNext(context: Context, imported: Imported) {
            scheduleAutomatic(context, imported) { now ->
                val last = context.importedDir.resolve(imported.uuid.toString())
                    .resolve("config.yaml").lastModified()

                if (last <= 0L) {
                    // A missing file returns zero. Allow a forced fetch later without
                    // treating every boot or clock change as another failed attempt.
                    now + retryDelay(imported, failures[imported.uuid] ?: 1)
                } else {
                    failures.remove(imported.uuid)
                    now + (imported.interval - (now - last)).coerceAtLeast(0)
                }
            }
        }

        fun scheduleRetry(context: Context, imported: Imported) {
            scheduleAutomatic(context, imported) { now ->
                val attempt = failures.merge(imported.uuid, 1) { count, _ ->
                    (count + 1).coerceAtMost(MAX_RETRY_SHIFT + 1)
                } ?: 1
                now + retryDelay(imported, attempt)
            }
        }

        private fun retryDelay(imported: Imported, attempt: Int): Long =
            minOf(imported.interval, RETRY_DELAY shl (attempt - 1))

        private inline fun scheduleAutomatic(
            context: Context,
            imported: Imported,
            triggerAt: (Long) -> Long,
        ) {
            if (imported.interval < RETRY_DELAY ||
                imported.type == Profile.Type.File ||
                imported.source.isBlank()
            ) {
                cancelNext(context, imported)
                return
            }

            val alarms = context.getSystemService<AlarmManager>() ?: return
            val intent = pendingIntentOf(context, imported)
            alarms.cancel(intent)
            alarms.set(AlarmManager.RTC, triggerAt(System.currentTimeMillis()), intent)
        }

        private suspend fun reset() = lock.withLock {
            initialized = false
        }

        private fun pendingIntentOf(context: Context, imported: Imported): PendingIntent {
            val intent = Intent(Intents.ACTION_PROFILE_REQUEST_UPDATE)
                .setComponent(ProfileReceiver::class.componentName)
                .setUUID(imported.uuid)

            return PendingIntent.getBroadcast(
                context,
                0,
                intent,
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
    }
}
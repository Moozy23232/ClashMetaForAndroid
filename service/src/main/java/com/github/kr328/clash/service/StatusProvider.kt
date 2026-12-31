package com.github.kr328.clash.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import com.github.kr328.clash.common.Global
import java.util.concurrent.atomic.AtomicLong

class StatusProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return when (method) {
            METHOD_REQUESTS -> {
                if (Binder.getCallingUid() != Process.myUid()) throw SecurityException()
                when (arg) {
                    "read", "record", "stop", "clear", "leave", "more" -> Unit
                    else -> return null
                }
                val monitor = requests ?: return null
                val result = monitor.request(arg!!, extras?.getString("session"), extras?.getLong("cursor") ?: 0L)
                result.takeIf { monitor === requests && serviceRunning }
            }
            METHOD_RUNTIME_STATUS -> Bundle().apply {
                putBoolean("running", serviceRunning)
                putBoolean("vpnReady", vpnReady)
                putLong("runningSinceElapsed", runningSinceElapsed)
                putLong("routeRevision", routeRevision.get())
                putBoolean("profileReady", profileReady)
            }
            METHOD_CURRENT_PROFILE -> {
                return if (serviceRunning)
                    Bundle().apply {
                        putString("name", currentProfile)
                    }
                else
                    null
            }
            else -> super.call(method, arg, extras)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw IllegalArgumentException("Stub!")
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        throw IllegalArgumentException("Stub!")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        throw IllegalArgumentException("Stub!")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw IllegalArgumentException("Stub!")
    }

    override fun getType(uri: Uri): String? {
        throw IllegalArgumentException("Stub!")
    }

    override fun onCreate(): Boolean {
        return true
    }

    companion object {
        const val METHOD_REQUESTS = "requests"
        @Volatile private var requests: RequestMonitor? = null
        const val METHOD_RUNTIME_STATUS = "runtimeStatus"
        const val METHOD_CURRENT_PROFILE = "currentProfile"

        private const val CLASH_SERVICE_RUNNING_FILE = "service_running.lock"

        @Volatile private var runningSinceElapsed: Long = -1L
        @Volatile internal var vpnReady: Boolean = false
        @Volatile internal var profileReady = false
        // Only a process-local revision crosses the status provider. Never send
        // configuration, selector names or subscription values to the cache.
        internal val routeRevision = AtomicLong()

        @Volatile var serviceRunning: Boolean = false
            set(value) {
                if (value && !field) {
                    requests = RequestMonitor.create()
                    runningSinceElapsed = SystemClock.elapsedRealtime()
                }
                if (!value) {
                    requests?.dispose()
                    requests = null
                    runningSinceElapsed = -1L
                    vpnReady = false
                    profileReady = false
                }
                field = value

                shouldStartClashOnBoot = value
            }
        var shouldStartClashOnBoot: Boolean
            get() = Global.application.filesDir.resolve(CLASH_SERVICE_RUNNING_FILE).exists()
            set(value) {
                Global.application.filesDir.resolve(CLASH_SERVICE_RUNNING_FILE).apply {
                    if (value)
                        createNewFile()
                    else
                        delete()
                }
            }
        var currentProfile: String? = null
    }
}

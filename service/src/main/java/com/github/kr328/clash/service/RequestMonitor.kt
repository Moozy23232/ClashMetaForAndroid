package com.github.kr328.clash.service

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.service.model.RequestWindow
import kotlinx.coroutines.*
import java.util.UUID

/**
 * One reader, shared by visible reads and an explicitly started, bounded recording.
 * A user switching apps unbinds RemoteService. The existing VPN process can keep the
 * opt-in recording without starting another service or changing the tunnel lifecycle.
 */
internal class RequestMonitor(
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
    private val wall: () -> Long,
    private val ready: () -> Boolean,
    private val read: () -> String,
    private val owner: (String) -> Int,
    private val vpnReady: () -> Boolean = { true },
    private val observe: (Boolean) -> Unit = {},
) {
    private val observationLock = Any()
    @Volatile private var observing = false

    // Never wait for a tracker scan on service teardown. The native switch only
    // installs/drops an empty, bounded cache for the existing process callback.
    private fun observeOwners(requested: Boolean) = synchronized(observationLock) {
        val enable = requested && !disposed && vpnReady()
        if (enable != observing) {
            observe(enable)
            observing = enable
        }
    }

    private fun fresh() = RequestWindow(UUID.randomUUID().toString(), read) {
        if (observing && !disposed && vpnReady()) owner(it) else -1
    }

    private fun resetWindow() {
        observeOwners(false)
        window = fresh()
    }

    private var window = fresh()
    private var timer: Job? = null
    private var forget: Job? = null
    @Volatile private var disposed = false

    // The service teardown path must never block on a tracker scan or a Binder call.
    fun dispose() {
        disposed = true
        observeOwners(false)
        scope.cancel()
    }

    private fun finish() {
        timer?.cancel()
        timer = null
        window.deadline = 0
        window.frozen = true
        observeOwners(false)
    }

    private fun begin(now: Long) {
        resetWindow()
        observeOwners(true)
        window.deadline = now + LIMIT
        val target = window
        target.sample(now, wall(), observing)
        timer = scope.launch {
            while (isActive) {
                delay(500)
                synchronized(this@RequestMonitor) {
                    if (disposed || window !== target || target.frozen) return@launch
                    val tick = elapsed()
                    if (tick >= target.deadline) {
                        finish()
                        return@launch
                    }
                    val available = ready()
                    observeOwners(available)
                    if (available) target.sample(tick, wall(), observing)
                }
            }
        }
    }

    @Synchronized
    fun request(action: String, client: String?, after: Long): Bundle? {
        if (disposed) return null
        val now = elapsed()
        if (window.deadline > 0 && now >= window.deadline) finish()
        if (action == "leave") {
            if (client == window.id && !window.frozen && window.deadline == 0L) {
                // The death fallback captures this window. A normal exit no
                // longer needs it to retain the history until its timeout.
                forget?.cancel()
                forget = null
                resetWindow()
            }
            return null
        }
        val available = ready()
        // A stale activity cannot clear or stop a newer session.
        if (client == window.id) {
            when (action) {
                "record" -> if (available && window.deadline == 0L) begin(now)
                "stop" -> if (window.deadline > 0) finish()
                "clear" -> {
                    timer?.cancel()
                    timer = null
                    resetWindow()
                }
            }
        }
        forget?.cancel()
        if (!window.frozen && window.deadline == 0L) {
            observeOwners(available)
            if (available && action != "more") window.sample(now, wall(), observing)
            // Also release ordinary observations after an abrupt UI process death.
            val current = window
            forget = scope.launch {
                delay(15_000)
                synchronized(this@RequestMonitor) {
                    if (isActive && window === current) resetWindow()
                }
            }
        }
        if (disposed) return null
        return window.page(client, after, action == "more", now).apply {
            putBoolean("ready", available || window.frozen)
        }
    }

    companion object {
        const val LIMIT = 600_000L
        fun create() = RequestMonitor(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            SystemClock::elapsedRealtime, System::currentTimeMillis,
            { StatusProvider.serviceRunning && StatusProvider.profileReady },
            { Clash.queryConnections() },
            { Clash.queryConnectionOwner(it) },
            { Build.VERSION.SDK_INT >= 29 && StatusProvider.vpnReady },
            { Clash.observeRequestOwners(it) },
        )
    }
}

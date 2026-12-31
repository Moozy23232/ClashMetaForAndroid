package com.github.kr328.clash.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Main thread only. A lifecycle or network event revalidates locally before any HTTPS request. */
internal class ExitRefresh<T : Any>(
    private val scope: CoroutineScope,
    private val automatic: () -> Boolean,
    private val route: suspend () -> ExitPath?,
    private val lookup: suspend (ExitRoute) -> T?,
    private val memory: Memory<T>,
    private val render: (State<T>) -> Unit,
) {
    sealed interface State<out T> {
        data object Idle : State<Nothing>
        data object Checking : State<Nothing>
        data class Unavailable(val reason: ExitBlock) : State<Nothing>
        data class Failed(val problem: NetworkProblem) : State<Nothing>
        data class Success<T>(val result: T) : State<T>
    }

    /** One process-local entry. No Activity, View, job or exception object is retained. */
    class Memory<T : Any> {
        internal var last: Pair<ExitRoute, State<T>>? = null
        internal var generation = 0L
        // Outlives a cancelled lookup or Activity recreation, independently of its result.
        internal var lastSigmaVpn: Long? = null
    }

    private var foreground = false
    private var job: Job? = null
    private var waitingForStop = false
    var restored = false
        private set

    fun start() {
        if (foreground) return
        foreground = true
        if (automatic()) schedule(manual = false) else clear()
    }

    fun stop() {
        foreground = false
        suspendDisplay()
    }

    /** Pending start / stop may be rejected. Keep the last confirmed route for a local recheck. */
    fun suspendDisplay() {
        job?.cancel()
        job = null
        waitingForStop = false
        restored = false
        render(State.Idle)
    }

    fun clear() {
        memory.generation++
        memory.last = null
        suspendDisplay()
    }

    fun selected(previous: String, requested: String, accepted: Boolean) {
        if (accepted && previous != requested) routeChanged()
    }

    fun serviceChanged(running: Boolean) {
        // Wait for the service to apply its profile and saved selectors.
        if (running) suspendDisplay() else routeChanged(stopping = true)
    }

    fun routeChanged(stopping: Boolean = false) {
        suspendDisplay()
        if (foreground && automatic()) schedule(manual = false, stopping = stopping)
    }

    fun networkChanged() {
        // A disappearing VPN may report an empty default and several capability updates.
        // Keep the existing local retry budget until it resolves or dispatches.
        if (waitingForStop && job?.isActive == true) return
        routeChanged()
    }

    fun manual() {
        if (!foreground) return
        suspendDisplay()
        schedule(manual = true)
    }

    private suspend fun confirmedRoute(): ExitPath = try {
        route() ?: ExitBlock.DEFAULT
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        ExitBlock.SERVICE
    }

    private fun schedule(manual: Boolean, stopping: Boolean = false) {
        waitingForStop = stopping
        val attempt = ++memory.generation
        job = scope.launch {
            fun active(): Boolean {
                ensureActive()
                return foreground && memory.generation == attempt && (manual || automatic())
            }
            if (!manual) {
                val cached = memory.last
                if (cached != null) {
                    val current = confirmedRoute()
                    if (!active()) return@launch
                    if (current == cached.first) {
                        restored = true
                        render(cached.second)
                        return@launch
                    }
                    // A route change must not resurrect the previous result on a later switch back.
                    if (current is ExitRoute) memory.last = null
                }
                delay(650)
            }
            if (!active()) return@launch
            // The stop broadcast can precede both TUN closure and the new default.
            // Retry only local observations. Never retry a third-party HTTP request here.
            var path = confirmedRoute()
            var leavingVpn = stopping || memory.last?.first?.session != null
            for (wait in longArrayOf(250, 500, 1000, 2000)) {
                if (!active()) return@launch
                if (path !is ExitBlock) break
                if (path == ExitBlock.RELEASING) leavingVpn = true
                if (!path.transient && !(leavingVpn && path == ExitBlock.DEFAULT)) break
                delay(wait)
                if (!active()) return@launch
                path = confirmedRoute()
            }
            if (!active()) return@launch
            waitingForStop = false
            if (path is ExitBlock) {
                render(State.Unavailable(path))
                return@launch
            }
            val key = path as ExitRoute
            val cached = memory.last
            if (!manual && cached != null && key == cached.first) {
                restored = true
                render(cached.second)
                return@launch
            }
            if (cached?.first != key) memory.last = null
            render(State.Checking)
            val state = try {
                val result = withTimeout(12_000L) { lookup(key) }
                if (result == null) State.Unavailable(ExitBlock.CHANGED) else State.Success(result)
            } catch (_: TimeoutCancellationException) {
                State.Failed(NetworkProblem.TIMEOUT)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                State.Failed(NetworkProblem.fromException(error))
            }
            if (!active()) return@launch
            val after = confirmedRoute()
            if (!active()) return@launch
            if (after != key || state is State.Unavailable) {
                render(State.Unavailable(after as? ExitBlock ?: ExitBlock.CHANGED))
                return@launch
            }
            if (automatic()) memory.last = key to state
            render(state)
        }
    }
}

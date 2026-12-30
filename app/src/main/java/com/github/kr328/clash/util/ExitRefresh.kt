package com.github.kr328.clash.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** A confirmed local route. No profile, host, node or address is used as a cache key. */
internal data class ExitRoute(
    val network: Long,
    val session: Long?,
    val revision: Long,
    val transports: Int = 0,
    val underlying: List<Long> = emptyList(),
)

/** Main thread only. A lifecycle or network event revalidates locally before any HTTPS request. */
internal class ExitRefresh<T : Any>(
    private val scope: CoroutineScope,
    private val automatic: () -> Boolean,
    private val route: suspend () -> ExitRoute?,
    private val lookup: suspend (ExitRoute) -> T?,
    private val memory: Memory<T>,
    private val render: (State<T>) -> Unit,
) {
    sealed interface State<out T> {
        data object Idle : State<Nothing>
        data object Checking : State<Nothing>
        data object Unavailable : State<Nothing>
        data class Failed(val problem: NetworkProblem) : State<Nothing>
        data class Success<T>(val result: T) : State<T>
    }

    /** One process-local entry. No Activity, View, job or exception object is retained. */
    class Memory<T : Any> {
        internal var last: Pair<ExitRoute, State<T>>? = null
        internal var generation = 0L
    }

    private var foreground = false
    private var job: Job? = null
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
        if (running) suspendDisplay() else routeChanged()
    }

    fun routeChanged() {
        suspendDisplay()
        if (foreground && automatic()) schedule(manual = false)
    }

    fun manual() {
        if (!foreground) return
        suspendDisplay()
        schedule(manual = true)
    }

    private suspend fun confirmedRoute(): ExitRoute? = try {
        route()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    private fun schedule(manual: Boolean) {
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
                    if (current != null) memory.last = null
                }
                delay(650)
            }
            if (!active()) return@launch
            val key = confirmedRoute()
            if (!active()) return@launch
            if (key == null) {
                render(State.Unavailable)
                return@launch
            }
            render(State.Checking)
            val state = try {
                val result = withTimeout(12_000L) { lookup(key) }
                if (result == null) State.Unavailable else State.Success(result)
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
            if (after != key || state == State.Unavailable) {
                render(State.Unavailable)
                return@launch
            }
            if (automatic()) memory.last = key to state
            render(state)
        }
    }
}

package com.github.kr328.clash.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Called on the main thread. No interval timer and no retries. */
internal class ExitRefresh<T : Any>(
    private val scope: CoroutineScope,
    private val automatic: () -> Boolean,
    private val lookup: suspend () -> T?,
    private val render: (State<T>) -> Unit,
) {
    sealed interface State<out T> {
        data object Idle : State<Nothing>
        data object Checking : State<Nothing>
        data object Unavailable : State<Nothing>
        data object Failed : State<Nothing>
        data class Success<T>(val result: T) : State<T>
    }

    private var foreground = false
    private var job: Job? = null

    fun start() {
        if (foreground) return
        foreground = true
        routeChanged()
    }

    fun stop() {
        foreground = false
        clear()
    }

    fun clear() {
        job?.cancel()
        job = null
        render(State.Idle)
    }

    fun selected(previous: String, requested: String, accepted: Boolean) {
        if (accepted && previous != requested) routeChanged()
    }

    fun serviceChanged(running: Boolean) {
        // ClashStart is emitted from onStartCommand, before the active profile
        // and saved selectors necessarily exist. ProfileLoaded will refresh.
        if (running) clear() else routeChanged()
    }

    fun routeChanged() {
        clear()
        if (foreground && automatic()) schedule(manual = false)
    }

    fun manual() {
        if (!foreground) return
        clear()
        schedule(manual = true)
    }

    private fun schedule(manual: Boolean) {
        job = scope.launch {
            if (!manual) {
                delay(650)
                if (!automatic()) return@launch
            }
            render(State.Checking)
            val state = try {
                val result = withTimeout(12_000L) { lookup() }
                if (result == null) State.Unavailable else State.Success(result)
            } catch (_: TimeoutCancellationException) {
                State.Failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                State.Failed
            }
            // A blocking platform call may finish after a replacement or stop.
            ensureActive()
            render(state)
        }
    }
}

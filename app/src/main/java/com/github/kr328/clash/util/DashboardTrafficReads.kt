package com.github.kr328.clash.util

/**
 * MainActivity serializes widget reads. Event refreshes and the one-second ticker can
 * occur in the same burst. Do not cache counters or postpone the next regular tick.
 */
internal class DashboardTrafficReads(private val clock: () -> Long) {
    private var generation = 0L
    private var lastStart = -1L
    private var includedSpeed = false

    fun reset() {
        generation++
        lastStart = -1L
    }

    suspend fun sample(
        speed: Boolean,
        totals: Boolean,
        visible: () -> Boolean,
        historyDue: Boolean,
        read: suspend (Boolean) -> Pair<Long, Long>,
    ): Pair<Long, Long>? {
        if ((!speed && !totals) || !visible()) return null
        val now = clock()
        val previous = lastStart
        // Coalesce bursts, never a sample due for the graph. Base the window on dispatch
        // time so a slow Binder reply does not hide the next regular read.
        if (previous >= 0L && now - previous in 0L until 200L &&
            (!speed || includedSpeed && !historyDue)) return null

        val session = generation
        val counters = read(speed)
        // onStop can run while the service is responding, even across a quick restart.
        if (session != generation || !visible()) return null
        lastStart = now
        includedSpeed = speed
        return counters
    }
}

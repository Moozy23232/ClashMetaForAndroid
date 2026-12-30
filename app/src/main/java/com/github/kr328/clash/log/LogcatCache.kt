package com.github.kr328.clash.log

import androidx.collection.CircularArray
import com.github.kr328.clash.core.model.LogMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LogcatCache {
    data class Snapshot(val sequence: Long, val removed: Int, val appended: List<LogMessage>)

    private val array = CircularArray<LogMessage>(CAPACITY)
    private val lock = Mutex()
    private val sequence = MutableStateFlow(0L)

    suspend fun append(msg: LogMessage) {
        lock.withLock {
            if (array.size() == CAPACITY) array.removeFromStart(1)
            array.addLast(msg)
            sequence.value += 1
        }
    }

    /** Each screen owns its position in this service's stream. Wait without polling
     * when idle and copy only entries that are still available and not yet shown. */
    suspend fun snapshot(after: Long): Snapshot {
        sequence.first { it > after }
        return lock.withLock {
            val end = sequence.value
            val added = minOf(end - after, array.size().toLong()).toInt()
            val retained = array.size() - added
            val previous = minOf(after, CAPACITY.toLong()).toInt()
            Snapshot(end, previous - retained, List(added) { array[retained + it] })
        }
    }

    companion object {
        const val CAPACITY = 128
    }
}

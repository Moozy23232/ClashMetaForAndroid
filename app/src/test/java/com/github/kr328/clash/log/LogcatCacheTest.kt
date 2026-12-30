package com.github.kr328.clash.log

import com.github.kr328.clash.core.model.LogMessage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.util.Date

class LogcatCacheTest {
    private fun entry(n: Int) = LogMessage(LogMessage.Level.Info, "Entry $n", Date(n.toLong()))

    @Test fun cursorsReceiveOnlyTheSurvivingDeltaEvenAcrossOverflow() = runBlocking {
        val cache = LogcatCache()
        repeat(5) { cache.append(entry(it)) }
        val first = cache.snapshot(0)
        assertEquals(5L, first.sequence)
        assertEquals(0, first.removed)
        assertEquals((0..4).map(::entry), first.appended)

        repeat(123) { cache.append(entry(it + 5)) }
        val full = cache.snapshot(first.sequence)
        assertEquals(0, full.removed)
        assertEquals((5..127).map(::entry), full.appended)
        var cursor = full.sequence
        repeat(100) {
            val next = entry(128 + it)
            cache.append(next)
            val step = cache.snapshot(cursor)
            assertEquals(1, step.removed)
            assertEquals(listOf(next), step.appended)
            cursor = step.sequence
        }

        repeat(300) { cache.append(entry(228 + it)) }
        val recent = (400..527).map(::entry)
        for ((offset, expected) in listOf(0L to 0, 5L to 5, cursor to 128)) {
            val result = cache.snapshot(offset)
            assertEquals(expected, result.removed)
            assertEquals(recent, result.appended)
        }
    }

    @Test fun anIdleReaderSuspendsWithoutConsumingAnotherReadersUpdates() = runBlocking {
        val cache = LogcatCache()
        val first = async(start = CoroutineStart.UNDISPATCHED) { cache.snapshot(0) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { cache.snapshot(0) }
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)
        cache.append(entry(1))
        assertEquals(withTimeout(2_000) { first.await() }, withTimeout(2_000) { second.await() })
        val pending = async(start = CoroutineStart.UNDISPATCHED) { cache.snapshot(1) }
        assertFalse(pending.isCompleted)
        pending.cancelAndJoin()
        cache.append(entry(2))
        assertEquals(listOf(entry(2)), cache.snapshot(1).appended)
    }

    @Test fun hidingCancelsTheWaitAndReturningKeepsTheSamePosition() = runBlocking {
        val cache = LogcatCache()
        val rendered = Channel<Pair<Int, List<LogMessage>>>(Channel.UNLIMITED)
        val cursors = mutableListOf<Long>()
        val stream = LogcatStream(this, { cursor ->
            cursors.add(cursor)
            cache.snapshot(cursor)
        }) { items, removed -> rendered.trySend(removed to items) }
        try {
            stream.setVisible(true)
            stream.setVisible(true)
            yield()
            assertEquals(listOf(0L), cursors)
            stream.setVisible(false)
            repeat(3) { cache.append(entry(it)) }
            yield()
            assertTrue(rendered.tryReceive().isFailure)
            assertEquals(listOf(0L), cursors)

            stream.setVisible(true)
            assertEquals(0 to (0..2).map(::entry), withTimeout(2_000) { rendered.receive() })
            stream.setVisible(false)
            repeat(150) { cache.append(entry(3 + it)) }
            yield()
            assertTrue(rendered.tryReceive().isFailure)
            assertEquals(listOf(0L, 0L), cursors)

            stream.setVisible(true)
            assertEquals(3 to (25..152).map(::entry), withTimeout(2_000) { rendered.receive() })
            assertEquals(listOf(0L, 0L, 3L), cursors)
        } finally {
            stream.setVisible(false)
        }
    }
}

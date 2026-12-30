package com.github.kr328.clash.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DashboardTrafficReadsTest {
    private var at = 0L
    private var visible = true
    private var nowCalls = 0
    private var totalCalls = 0
    private val reader = DashboardTrafficReads { at }

    private suspend fun sample(speed: Boolean = true, totals: Boolean = true, due: Boolean = false) =
        reader.sample(speed, totals, { visible }, historyDue = due) { instant ->
            if (instant) nowCalls++
            totalCalls++
            (if (instant) at else 0L) to totalCalls.toLong()
        }

    @Test fun startupEventsShareOneReadAndDoNotSlowTheNextSecond() = runBlocking {
        assertEquals(0L to 1L, sample())
        for (time in listOf(1L, 30L, 199L)) {
            at = time
            assertNull(sample())
        }
        for (i in 1..60) {
            at = i * 1_000L
            assertEquals(at to (i + 1L), sample())
            assertNull(sample())
        }
        assertEquals(61, nowCalls)
        assertEquals(61, totalCalls)
        at += 200
        assertNotNull(sample())
    }

    @Test fun hiddenAndUnconfiguredCardsSkipReadsAndSpeedCanBeEnabledImmediately() = runBlocking {
        visible = false
        repeat(10) { at += 1_000; assertNull(sample()) }
        visible = true
        assertNull(sample(speed = false, totals = false))
        assertEquals(0, totalCalls)
        assertEquals(0L to 1L, sample(speed = false))
        assertEquals(0, nowCalls)
        assertEquals(at to 2L, sample(speed = true, totals = false))
        assertEquals(1, nowCalls)
        reader.reset()
        assertEquals(at to 3L, sample())
    }

    @Test fun backgroundBetweenDispatchAndReplyDiscardsOnlyThatResult() = runBlocking {
        val result = reader.sample(true, true, { visible }, historyDue = false) {
            visible = false
            12L to 34L
        }
        assertNull(result)
        visible = true
        assertEquals(0L to 1L, sample())
    }

    @Test fun lateResultFromAReplacedSessionCannotBlockANewSample() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            reader.sample(true, true, { visible }, historyDue = false) {
                release.await()
                7L to 99L
            }
        }
        reader.reset()
        release.complete(Unit)
        assertNull(old.await())
        assertEquals(0L to 1L, sample())
    }

    @Test fun eventJustBeforeTheNextChartPointCannotSwallowTheTick() = runBlocking {
        assertNotNull(sample(due = true))
        at = 865
        assertNotNull(sample())
        at = 1_000
        assertEquals(1_000L to 3L, sample(due = true))
        assertNull(sample())
        at = 2_000
        assertEquals(2_000L to 4L, sample(due = true))
    }

    @Test fun slowReadsUseTheStartTimeAndRetainBothLongValues() = runBlocking {
        val raw = Long.MIN_VALUE to Long.MAX_VALUE
        assertEquals(raw, reader.sample(true, true, { visible }, historyDue = false) {
            at += 990
            raw
        })
        at += 10
        assertNotNull(sample())
    }
}

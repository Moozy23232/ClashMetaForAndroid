package com.github.kr328.clash.service

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ProfileStartsTest {
    @Test fun waitForGraceAndRemainingWorkEvenWhenLastStartIsDone() {
        val stops = mutableListOf<Int>()
        val starts = ProfileStarts { stops.add(it) }
        val grace = Job()
        val first = Job()
        starts.track(null, grace)
        starts.track(1, first)
        starts.track(2, Job().apply { complete() })
        grace.complete()
        assertTrue(stops.isEmpty())
        first.complete()
        assertEquals(listOf(2), stops)
    }

    @Test fun noOpStartsAndCancellationDoNotLoseTheLastId() {
        val stops = mutableListOf<Int>()
        val starts = ProfileStarts { stops.add(it) }
        val grace = Job()
        starts.track(null, grace)
        starts.track(1, null)
        assertTrue(stops.isEmpty())
        grace.complete()
        assertEquals(listOf(1), stops)
        val active = Job()
        starts.track(2, active)
        starts.track(3, null)
        active.cancel()
        assertEquals(listOf(1, 3), stops)
    }

    @Test fun newStartBetweenDrainAndStopRetainsItsOwnLifetime() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val stops = mutableListOf<Int>()
        val starts = ProfileStarts { id ->
            if (id == 1) {
                entered.countDown()
                resume.await(5, TimeUnit.SECONDS)
            }
            stops.add(id)
        }
        val first = Job()
        val second = Job()
        starts.track(1, first)
        val stopping = thread { first.complete() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            starts.track(2, second)
        } finally {
            resume.countDown()
            stopping.join()
        }
        assertEquals(listOf(1), stops)
        second.complete()
        assertEquals(listOf(1, 2), stops)
    }
}

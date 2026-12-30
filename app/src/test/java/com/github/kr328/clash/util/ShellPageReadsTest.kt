package com.github.kr328.clash.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShellPageReadsTest {
    private val reads = ShellPageReads()

    @Test fun initialPagerNotificationDoesNotRepeatForegroundWork() {
        reads.started(0)
        assertFalse(reads.select(0, current = 0, visible = true))
        assertTrue(reads.select(1, current = 1, visible = true))
        assertTrue(reads.select(0, current = 0, visible = true))
    }

    @Test fun delayedPagerCallbacksOnlyRefreshTheCurrentPage() {
        reads.started(0)
        assertFalse(reads.select(1, current = 3, visible = true))
        assertFalse(reads.select(2, current = 3, visible = true))
        assertTrue(reads.select(3, current = 3, visible = true))
        assertFalse(reads.select(2, current = 2, visible = false))
        reads.started(2)
        assertFalse(reads.select(2, current = 2, visible = true))
        assertTrue(reads.select(1, current = 1, visible = true))
    }

    @Test fun quickReturnAfterASkippedPageStillRefreshesHome() {
        reads.started(0)
        assertFalse(reads.select(1, current = 0, visible = true))
        assertTrue(reads.select(0, current = 0, visible = true))
    }

    @Test fun hiddenCardsDeferChangesAndDoNotConsumeThem() = runBlocking {
        var listReads = 0
        var runtimeReads = 0
        suspend fun home(profile: Boolean) {
            reads.duration { runtimeReads++ }
            reads.profiles(false, profile) { listReads++ }
        }
        home(true)
        repeat(4) { reads.invalidate(profileChanged = true) }
        repeat(2) { home(false) }
        assertEquals(1, listReads)
        assertEquals(2, runtimeReads)
        repeat(2) { home(true) }
        assertEquals(2, listReads)
        assertEquals(2, runtimeReads)
        reads.invalidate(profileChanged = false)
        home(true)
        assertEquals(2, listReads)
        assertEquals(3, runtimeReads)
    }

    @Test fun profilePageAlwaysReadsAndSharesSwitcherAvailability() = runBlocking {
        var count = 0
        reads.profiles(false, false) { count++ }
        assertEquals(0, count)
        reads.invalidate(profileChanged = true)
        repeat(2) { reads.profiles(true, false) { count++ } }
        reads.profiles(false, true) { count++ }
        assertEquals(2, count)
        reads.invalidate(profileChanged = true)
        reads.profiles(false, true) { count++ }
        assertEquals(3, count)
    }

    @Test fun interruptedLoadDoesNotMarkSnapshotAsRead() = runBlocking {
        assertTrue(runCatching { reads.duration { error("interrupted") } }.isFailure)
        assertTrue(runCatching { reads.profiles(false, true) { error("interrupted") } }.isFailure)
        var retried = 0
        reads.duration { retried++ }
        reads.profiles(false, true) { retried++ }
        assertEquals(2, retried)
    }
}

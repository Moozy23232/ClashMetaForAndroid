package com.github.kr328.clash.service.clash.module

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ConfigLoadWindowTest {
    @Test fun delayedStartNeverEntersTheNextSession() {
        val old = ConfigLoadWindow()
        val current = ConfigLoadWindow()
        old.retire()
        old.retire()
        assertNull(old.start { error("the old module crossed reset") })
        val result = CompletableDeferred(Unit)
        assertSame(result, current.start { result })
        assertSame(result, current.start { result })
    }

    @Test fun retireWaitsForRegistrationButNotForParsing() {
        val window = ConfigLoadWindow()
        val result = CompletableDeferred<Unit>()
        val started = CountDownLatch(1)
        val retiring = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val done = executor.submit {
                check(started.await(5, TimeUnit.SECONDS))
                retiring.countDown()
                window.retire()
                returned.countDown()
            }
            assertSame(result, window.start {
                started.countDown()
                assertTrue(retiring.await(5, TimeUnit.SECONDS))
                assertFalse(returned.await(100, TimeUnit.MILLISECONDS))
                result
            })
            done.get(5, TimeUnit.SECONDS)
            assertFalse(result.isCompleted)
            assertNull(window.start { error("registered after retirement") })
        } finally {
            result.cancel()
            executor.shutdownNow()
        }
    }
}

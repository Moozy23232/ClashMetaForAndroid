package com.github.kr328.clash.util

import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflinePreviewCacheTest {
    @get:Rule val directory = TemporaryFolder()
    private val profile = UUID(0, 1)
    private val calls = AtomicInteger()

    private fun File.replaceWith(name: String) {
        writeText(name)
        check(setLastModified(1_700_000_000_000L))
    }

    private fun read(file: File): List<OfflineGroup> {
        calls.incrementAndGet()
        return listOf(OfflineGroup(file.readText(), "select", emptyList()))
    }

    @Test fun simultaneousSheetAndPageShareTheSameCompletedSnapshot() = runBlocking {
        val file = directory.newFile().apply { replaceWith("first") }
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val cache = OfflinePreviewCache { input, _ ->
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            read(input)
        }
        val page = async { cache.get(profile, 1, file, "") }
        withTimeout(5_000) { entered.await() }
        val sheet = async(start = CoroutineStart.UNDISPATCHED) { cache.get(profile, 1, file, "") }
        release.countDown()
        assertSame(page.await(), sheet.await())
        assertEquals(1, calls.get())
    }

    @Test fun invalidationWinsWhenAStaleReaderReturnsAfterAnEqualSizeRewrite() = runBlocking {
        val file = directory.newFile().apply { replaceWith("first") }
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val cache = OfflinePreviewCache { input, _ ->
            read(input).also {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        val previous = async { cache.get(profile, 1, file, "") }
        withTimeout(5_000) { entered.await() }
        file.replaceWith("other")
        cache.invalidate()
        release.countDown()
        previous.await()
        val fresh = cache.get(profile, 1, file, "")
        assertEquals("other", fresh.single().name)
        assertSame(fresh, cache.get(profile, 1, file, ""))
        assertEquals(2, calls.get())
    }

    @Test fun fileAndProfileVersionsRemainPartOfTheKey() = runBlocking {
        val file = directory.newFile().apply { replaceWith("first") }
        val cache = OfflinePreviewCache { input, _ -> read(input) }
        val old = cache.get(profile, 1, file, "")
        repeat(12) { assertSame(old, cache.get(profile, 1, file, "")) }
        file.replaceWith("other")
        assertEquals("other", cache.get(profile, 2, file, "").single().name)
        file.replaceWith("third")
        val different = UUID(0, 2)
        assertEquals("third", cache.get(different, 2, file, "").single().name)
        file.replaceWith("longer")
        assertEquals("longer", cache.get(different, 2, file, "").single().name)
        check(file.setLastModified(file.lastModified() + 5_000))
        cache.get(different, 2, file, "")
        assertEquals(5, calls.get())
    }

    @Test fun changedDuringParsingCannotBeCachedUnderOriginalMetadata() = runBlocking {
        val file = directory.newFile().apply { replaceWith("first") }
        val cache = OfflinePreviewCache { input, _ ->
            read(input).also { if (calls.get() == 1) input.replaceWith("longer") }
        }
        cache.get(profile, 1, file, "")
        file.replaceWith("other")
        assertEquals("other", cache.get(profile, 1, file, "").single().name)
        assertEquals(2, calls.get())
    }
}

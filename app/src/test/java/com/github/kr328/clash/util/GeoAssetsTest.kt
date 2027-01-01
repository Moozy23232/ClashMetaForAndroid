package com.github.kr328.clash.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GeoAssetsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsOnceThenSkipsWarmStarts() {
        val dir = tempFolder.newFolder("geo")
        val opens = AtomicInteger(0)
        val payload = mapOf(
            "geoip.metadb" to "geoip-v1",
            "geosite.dat" to "geosite-v1",
            "ASN.mmdb" to "asn-v1",
            "BundleMRS.7z" to "mrs-v1",
        )
        val updateDate = 1_700_000_000_000L

        ensureBundledGeoFiles(dir, updateDate) { name ->
            opens.incrementAndGet()
            ByteArrayInputStream(payload.getValue(name).toByteArray())
        }
        assertEquals(4, opens.get())
        payload.forEach { (name, expected) ->
            assertEquals(expected, File(dir, name).readText())
        }

        // Warm start with identical updateDate must not reopen any asset.
        ensureBundledGeoFiles(dir, updateDate) { name ->
            opens.incrementAndGet()
            ByteArrayInputStream(payload.getValue(name).toByteArray())
        }
        assertEquals(4, opens.get())
    }

    @Test
    fun replacesStaleFilesOnUpgradeAndHealsMissingOrEmptyFiles() {
        val dir = tempFolder.newFolder("geo-upgrade")
        val names = listOf("a.db", "b.db")
        val v1Time = System.currentTimeMillis() - 10_000L
        var version = "v1"
        val opened = mutableListOf<String>()

        ensureBundledGeoFiles(dir, v1Time, names) { name ->
            opened.add("$name:$version")
            ByteArrayInputStream("$name-$version".toByteArray())
        }
        assertEquals(listOf("a.db:v1", "b.db:v1"), opened)

        // Delete one and truncate the other; same updateDate must heal both.
        File(dir, "a.db").delete()
        File(dir, "b.db").writeBytes(ByteArray(0))
        opened.clear()
        ensureBundledGeoFiles(dir, v1Time, names) { name ->
            opened.add("$name:$version")
            ByteArrayInputStream("$name-$version".toByteArray())
        }
        assertEquals(listOf("a.db:v1", "b.db:v1"), opened)

        // Simulate upgrade: make existing files older than updateDate.
        val v2Time = System.currentTimeMillis() + 5_000L
        version = "v2"
        opened.clear()
        ensureBundledGeoFiles(dir, v2Time, names) { name ->
            opened.add("$name:$version")
            ByteArrayInputStream("$name-$version".toByteArray())
        }
        assertEquals(listOf("a.db:v2", "b.db:v2"), opened)
        assertEquals("a.db-v2", File(dir, "a.db").readText())
        assertEquals("b.db-v2", File(dir, "b.db").readText())
    }

    @Test
    fun concurrentCallersExtractEachAssetExactlyOnce() {
        val dir = tempFolder.newFolder("geo-concurrent")
        val names = listOf("geoip.metadb", "geosite.dat")
        val opens = AtomicInteger(0)
        val threads = 6
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val jobs = List(threads) {
                pool.submit {
                    try {
                        start.await()
                        ensureBundledGeoFiles(dir, 1_700_000_000_000L, names) { name ->
                            opens.incrementAndGet()
                            Thread.sleep(15)
                            ByteArrayInputStream("content-$name".toByteArray())
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            jobs.forEach { it.get() }
            assertEquals(names.size, opens.get())
            assertFalse(dir.resolve(".geo.installing").exists())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun partialReadClosesTheStreamAndKeepsThePreviousFile() {
        val dir = tempFolder.newFolder("interrupted")
        val target = dir.resolve("geo.dat").apply { writeText("installed") }
        val update = target.lastModified() + 3000L
        val names = listOf(target.name)
        var closed = false
        val source = object : InputStream() {
            var remaining = 2048
            override fun read(): Int = if (remaining-- > 0) 1 else throw IOException("fault")
            override fun close() { closed = true }
        }

        assertThrows(IOException::class.java) {
            ensureBundledGeoFiles(dir, update, names) { source }
        }
        assertTrue(closed)
        assertEquals("installed", target.readText())
        assertFalse(dir.resolve(".geo.installing").exists())
        assertThrows(IOException::class.java) {
            ensureBundledGeoFiles(dir, update, names) { ByteArrayInputStream(byteArrayOf()) }
        }
        assertEquals("installed", target.readText())

        // Simulate a process exit after creating the staging file.
        dir.resolve(".geo.installing").writeText("partial")
        ensureBundledGeoFiles(dir, update, names) { "recovered".byteInputStream() }
        assertEquals("recovered", target.readText())
        assertFalse(dir.resolve(".geo.installing").exists())
        ensureBundledGeoFiles(dir, update, names) { error("copied twice") }
    }

    @Test
    fun neverDeletesDestinationOnFailedReplacement() {
        val dir = tempFolder.newFolder("rename-error")
        val previous = dir.resolve("geo.dat").apply { mkdir() }
        val child = previous.resolve("untouched").apply { writeText("old") }

        assertThrows(IOException::class.java) {
            ensureBundledGeoFiles(dir, 1, listOf(previous.name)) { "new".byteInputStream() }
        }
        assertEquals("old", child.readText())
        assertFalse(dir.resolve(".geo.installing").exists())
    }

    @Test
    fun preservesNewerDatabaseWhenAnotherIsMissing() {
        val dir = tempFolder.newFolder("core-updated")
        val current = dir.resolve("a").apply { writeText("newer") }
        ensureBundledGeoFiles(dir, current.lastModified() - 5000L, listOf("a", "b")) { name ->
            assertEquals("b", name)
            "bundled".byteInputStream()
        }
        assertEquals("newer", current.readText())
        assertEquals("bundled", dir.resolve("b").readText())
    }

    @Test
    fun keepsDatabaseRefreshedWhileAssetWasStreaming() {
        val dir = tempFolder.newFolder("concurrent-refresher")
        val target = dir.resolve("geo.dat").apply { writeText("outdated") }
        val update = target.lastModified() + 5_000L
        ensureBundledGeoFiles(dir, update, listOf(target.name)) {
            object : ByteArrayInputStream("bundled".toByteArray()) {
                override fun close() {
                    super.close()
                    target.writeText("refreshed")
                    assertTrue(target.setLastModified(update + 5_000L))
                }
            }
        }
        assertEquals("refreshed", target.readText())
        assertFalse(dir.resolve(".geo.installing").exists())
    }
}

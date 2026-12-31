package com.github.kr328.clash.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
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
            repeat(threads) {
                pool.execute {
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
            assertEquals(names.size, opens.get())
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        } finally {
            pool.shutdownNow()
        }
    }
}

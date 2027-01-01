package com.github.kr328.clash.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

private val bundledGeoFiles = listOf("geoip.metadb", "geosite.dat", "ASN.mmdb", "BundleMRS.7z")

private fun File.isCurrentGeoFile(updateDate: Long) =
    isFile && length() > 0L && lastModified() >= updateDate

// Both the UI and :background run Application.onCreate. Synchronize callers
// within one JVM before taking the process lock (overlapping NIO locks throw).
@Synchronized
internal fun ensureBundledGeoFiles(
    dir: File,
    updateDate: Long,
    names: List<String> = bundledGeoFiles,
    openAsset: (String) -> InputStream,
) {
    // Preserve newer files, including data refreshed by the running core.
    if (names.all { dir.resolve(it).isCurrentGeoFile(updateDate) }) return
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
        throw IOException("Could not create the Geo directory")
    }

    RandomAccessFile(dir.resolve(".geo.lock"), "rw").use { lock ->
        lock.channel.lock().use {
            for (name in names) {
                val target = dir.resolve(name)
                if (target.isCurrentGeoFile(updateDate)) continue // Another process may have finished.
                installAsset(dir, target, updateDate, openAsset)
            }
        }
    }
}

private fun installAsset(
    dir: File,
    target: File,
    updateDate: Long,
    openAsset: (String) -> InputStream,
) {
    // The lock allows one staging file for all assets. Reclaim it after an
    // interrupted copy. Neither an empty stream nor a failed rename can
    // truncate the previous database.
    val staging = dir.resolve(".geo.installing")
    if ((staging.exists() && !staging.delete()) || !staging.createNewFile()) {
        throw IOException("Could not prepare the Geo staging file")
    }
    try {
        FileOutputStream(staging).use { output ->
            openAsset(target.name).use { source ->
                if (source.copyTo(output, 64 * 1024) == 0L) {
                    throw IOException("Empty asset ${target.name}")
                }
            }
            output.fd.sync()
        }
        if (staging.lastModified() < updateDate && !staging.setLastModified(updateDate)) {
            throw IOException("Could not set the timestamp for ${target.name}")
        }
        // A core refresh can finish while the asset is still being read.
        if (target.isCurrentGeoFile(updateDate)) return
        // Same-directory rename is atomic on the Android app filesystem.
        if (!staging.renameTo(target)) throw IOException("Could not replace ${target.name}")
    } finally {
        if (staging.exists()) staging.delete()
    }
}

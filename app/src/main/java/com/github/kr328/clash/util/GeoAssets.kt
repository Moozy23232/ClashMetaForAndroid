package com.github.kr328.clash.util

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile

internal val BUNDLED_GEO_FILES = listOf("geoip.metadb", "geosite.dat", "ASN.mmdb", "BundleMRS.7z")

private val geoProcessLock = Any()

private const val GEO_STAMP_FILE = ".geo_stamp"
private const val GEO_LOCK_FILE = ".geo.lock"

/**
 * Ensures bundled Geo databases are extracted atomically and exactly once per package update
 * across both the UI process and the :background service process.
 */
internal fun ensureBundledGeoFiles(
    dir: File,
    updateDate: Long,
    names: List<String> = BUNDLED_GEO_FILES,
    openAsset: (String) -> InputStream,
) {
    val stampFile = File(dir, GEO_STAMP_FILE)
    val expectedStamp = updateDate.toString()
    if (isGeoDirectoryUpToDate(dir, stampFile, expectedStamp, names)) {
        return
    }

    synchronized(geoProcessLock) {
        dir.mkdirs()
        RandomAccessFile(File(dir, GEO_LOCK_FILE), "rw").channel.use { channel ->
            channel.lock().use {
                if (isGeoDirectoryUpToDate(dir, stampFile, expectedStamp, names)) {
                    return
                }
                val mtime = maxOf(System.currentTimeMillis(), updateDate)
                for (name in names) {
                    val target = File(dir, name)
                    if (target.isFile && target.length() > 0L && target.lastModified() >= updateDate) {
                        continue
                    }
                    writeFileAtomically(dir, target, mtime) { out ->
                        openAsset(name).use { input ->
                            input.copyTo(out)
                        }
                    }
                }
                writeFileAtomically(dir, stampFile, mtime) { out ->
                    out.write(expectedStamp.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }
}

private fun isGeoDirectoryUpToDate(
    dir: File,
    stampFile: File,
    expectedStamp: String,
    names: List<String>,
): Boolean {
    if (!stampFile.isFile) return false
    val recorded = try {
        stampFile.readText(Charsets.UTF_8).trim()
    } catch (_: Exception) {
        return false
    }
    if (recorded != expectedStamp) return false
    return names.all { name ->
        val file = File(dir, name)
        file.isFile && file.length() > 0L
    }
}

private fun writeFileAtomically(
    dir: File,
    target: File,
    lastModified: Long,
    write: (FileOutputStream) -> Unit,
) {
    val tmp = File.createTempFile("${target.name}.", ".tmp", dir)
    var renamed = false
    try {
        FileOutputStream(tmp).use { out ->
            write(out)
            out.fd.sync()
        }
        tmp.setLastModified(lastModified)
        if (tmp.renameTo(target)) {
            renamed = true
        } else {
            target.delete()
            check(tmp.renameTo(target)) { "Failed to replace ${target.name}" }
            renamed = true
        }
    } finally {
        if (!renamed && tmp.exists()) {
            tmp.delete()
        }
    }
}

package com.github.kr328.clash.util

import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One immutable snapshot shared by the proxy preview and the dashboard shortcut. */
internal class OfflinePreviewCache(
    private val read: (File, String) -> List<OfflineGroup> = ::loadOfflineGroups,
) {
    private data class Key(val id: UUID, val updatedAt: Long, val modified: Long, val size: Long)
    private class Snapshot(val key: Key? = null, val groups: List<OfflineGroup> = emptyList())

    private val current = AtomicReference(Snapshot())
    private val loading = Mutex()

    // Called from Main. An older parse finishing on IO must not repopulate this slot,
    // even when a replacement profile file happens to have the same length and mtime.
    fun invalidate() = current.set(Snapshot())

    suspend fun get(id: UUID, updatedAt: Long, file: File, hint: String): List<OfflineGroup> =
        withContext(Dispatchers.IO) {
            loading.withLock {
                val previous = current.get()
                val key = Key(id, updatedAt, file.lastModified(), file.length())
                if (previous.key == key) return@withLock previous.groups

                val groups = read(file, hint)
                ensureActive()
                val stable = file.lastModified() == key.modified && file.length() == key.size
                current.compareAndSet(previous, if (stable) Snapshot(key, groups) else Snapshot())
                groups
            }
        }
}

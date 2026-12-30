package com.github.kr328.clash.design.model

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job

/** Main-thread ownership. Reloading, reordering or filtering rows does not finish a test. */
internal class DelayTests(private val refresh: (Int) -> Unit) {
    private val groups = mutableMapOf<Int, MutableMap<String?, Job>>()

    fun testing(group: Int, node: String? = null): Boolean {
        val jobs = groups[group] ?: return false
        return jobs.containsKey(null) || jobs.containsKey(node)
    }

    // Each caller owns a separate child coroutine. Different members may be
    // tested concurrently, but never race a second check on the same target.
    suspend fun run(group: Int, node: String?, check: suspend () -> Unit) {
        val jobs = groups.getOrPut(group) { mutableMapOf() }
        if (testing(group, node) || (node == null && jobs.isNotEmpty())) return
        val owner = currentCoroutineContext().job
        jobs[node] = owner
        try {
            refresh(group)
            check()
        } finally {
            if (groups[group] === jobs && jobs[node] === owner) {
                jobs.remove(node)
                if (jobs.isEmpty()) groups.remove(group)
                refresh(group)
            }
        }
    }

    fun cancel() {
        val old = groups.toMap()
        groups.clear()
        old.forEach { (group, jobs) ->
            jobs.values.forEach { it.cancel() }
            refresh(group)
        }
    }
}

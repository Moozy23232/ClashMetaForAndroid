package com.github.kr328.clash.util

import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.design.model.ProxyState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * One ordinary group refresh per visible page. Called on Main, including the worker
 * continuations. The query itself uses withClash on IO. Manual tests and choices
 * are separate operations and never children of this job.
 */
internal class ProxyGroupReads(private val scope: CoroutineScope) {
    private val limit = 10
    private val permits = Semaphore(limit)
    private var batch: Job? = null
    private var manual = BooleanArray(0)
    var interrupted = false
        private set

    fun stop() {
        if (batch?.isActive == true) interrupted = true
        batch?.cancel()
        batch = null
        manual = BooleanArray(0)
    }

    fun selected(index: Int) {
        // Comparing just the name misses A -> B -> A during a slow read.
        if (index in manual.indices) manual[index] = true
    }

    fun refresh(
        states: List<ProxyState>,
        visible: () -> Boolean,
        query: suspend (Int) -> ProxyGroup,
        publish: suspend (Int, ProxyGroup) -> Unit,
    ) {
        stop()
        interrupted = states.isNotEmpty() && !visible()
        if (states.isEmpty() || interrupted) return
        val choices = BooleanArray(states.size)
        manual = choices
        batch = scope.launch {
            var next = 0
            repeat(minOf(limit, states.size)) {
                launch worker@{
                    while (next < states.size) {
                        val index = next++
                        val state = states[index]
                        val before = state.now
                        // A synchronous Binder call from a cancelled batch can still
                        // be returning. Share the cap across replacement batches.
                        val group = permits.withPermit {
                            ensureActive()
                            if (!visible()) {
                                interrupted = true
                                return@worker
                            }
                            query(index)
                        }
                        ensureActive()
                        if (!visible()) {
                            interrupted = true
                            return@worker
                        }
                        if (!choices[index] && state.now == before) state.now = group.now
                        publish(index, group)
                    }
                }
            }
        }
    }
}

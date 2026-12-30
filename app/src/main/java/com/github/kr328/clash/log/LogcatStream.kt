package com.github.kr328.clash.log

import com.github.kr328.clash.core.model.LogMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Runs on the screen's main scope. Capture and file writing belong to the service. */
internal class LogcatStream(
    private val scope: CoroutineScope,
    private val next: suspend (Long) -> LogcatCache.Snapshot,
    private val show: (List<LogMessage>, Int) -> Unit,
) {
    private var position = 0L
    private var job: Job? = null

    fun setVisible(visible: Boolean) {
        if (!visible) {
            job?.cancel()
            job = null
        } else if (job?.isActive != true) {
            job = scope.launch {
                while (isActive) {
                    val batch = next(position)
                    ensureActive()
                    show(batch.appended, batch.removed)
                    position = batch.sequence
                    delay(500)
                }
            }
        }
    }
}

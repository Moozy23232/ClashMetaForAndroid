package com.github.kr328.clash.design

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import androidx.core.content.getSystemService
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.adapter.LogMessageAdapter
import com.github.kr328.clash.design.databinding.DesignLogcatBinding
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.*
import kotlinx.coroutines.launch

class LogcatDesign(
    context: Context,
    private val streaming: Boolean,
) : Design<LogcatDesign.Request>(context) {
    enum class Request {
        Close, Delete, Export
    }

    private val binding = DesignLogcatBinding
        .inflate(context.layoutInflater, context.root, false)
    private val adapter = LogMessageAdapter(context) {
        launch {
            val data = ClipData.newPlainText("log_message", it.message)

            context.getSystemService<ClipboardManager>()?.setPrimaryClip(data)

            showToast(R.string.copied, ToastDuration.Short)
        }
    }

    private val live = if (streaming) ArrayDeque<LogMessage>() else null

    // The Activity delivers both cached file contents and live deltas on the main thread.
    fun patchMessages(appended: List<LogMessage>, removed: Int) {
        val list = binding.recyclerList
        val follow = streaming && list.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                !list.canScrollVertically(-1)

        val start = if (live == null) {
            // A history file is loaded once. Reuse it for display and export.
            adapter.messages = appended
            0
        } else {
            repeat(removed) { live.removeFirst() }
            val kept = live.size
            live.addAll(appended)
            adapter.messages = live
            kept
        }

        if (removed > 0) adapter.notifyItemRangeRemoved(0, removed)
        if (appended.isNotEmpty()) {
            adapter.notifyItemRangeInserted(start, appended.size)
            if (follow) list.scrollToPosition(adapter.itemCount - 1)
        }
    }

    override val root: View
        get() = binding.root

    init {
        binding.self = this
        binding.streaming = streaming

        binding.activityBarLayout.applyFrom(context)

        binding.recyclerList.bindAppBarElevation(binding.activityBarLayout)

        binding.recyclerList.layoutManager = LinearLayoutManager(context).apply {
            if (streaming) {
                reverseLayout = true
                stackFromEnd = true
            }
        }
        binding.recyclerList.adapter = adapter
    }
}

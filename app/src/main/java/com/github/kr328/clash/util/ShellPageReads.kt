package com.github.kr328.clash.util

/**
 * The shell retains all four views. Invalidation is independent of visibility.
 * Calls run serially in MainActivity's event loop. Only keep flags here, never a profile, group list or service response.
 */
internal class ShellPageReads {
    private var selected: Int? = null
    private var durationPending = true
    private var profilesPending = true

    fun invalidate(profileChanged: Boolean) {
        durationPending = true
        if (profileChanged) profilesPending = true
    }

    // ActivityStart already refreshes the selected page. ViewPager2 can also report its
    // initial position, or deliver several intermediate selections after a slow read.
    fun started(current: Int) {
        selected = current
    }

    fun select(tab: Int, current: Int, visible: Boolean): Boolean {
        val changed = selected != tab
        selected = tab
        return changed && visible && tab == current
    }

    suspend fun duration(load: suspend () -> Unit) {
        if (durationPending) {
            load()
            durationPending = false
        }
    }

    suspend fun profiles(listVisible: Boolean, cardVisible: Boolean, load: suspend () -> Unit) {
        if (listVisible || (cardVisible && profilesPending)) {
            load()
            profilesPending = false
        }
    }
}

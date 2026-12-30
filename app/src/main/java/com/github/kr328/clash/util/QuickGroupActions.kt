package com.github.kr328.clash.util

import com.github.kr328.clash.design.view.GroupAction
import com.github.kr328.clash.design.view.QuickGroup

/** A sheet can act only on its last displayed live group. The caller re-reads it after each action. */
internal class QuickGroupActions(
    private val select: suspend (String, String) -> Boolean,
    private val test: suspend (String, String?) -> Unit,
    private val selected: (String, String, Boolean) -> Unit,
) {
    suspend fun apply(name: String, shown: QuickGroup?, action: GroupAction): Boolean {
        return when (action) {
            GroupAction.Load -> true
            is GroupAction.Test -> {
                if (shown == null || shown.name != name) return false
                val node = action.node
                if (node != null && shown.nodes.none { it.name == node }) return false
                test(name, node)
                true
            }
            is GroupAction.Select -> {
                if (shown == null || shown.name != name || !shown.selectable || shown.nodes.none { it.name == action.node }) return false
                if (action.node == shown.current) return true
                val accepted = select(name, action.node)
                selected(shown.current, action.node, accepted)
                accepted
            }
        }
    }
}

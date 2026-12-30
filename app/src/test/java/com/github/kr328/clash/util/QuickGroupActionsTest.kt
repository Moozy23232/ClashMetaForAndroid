package com.github.kr328.clash.util

import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.view.GroupAction
import com.github.kr328.clash.design.view.QuickGroup
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class QuickGroupActionsTest {
    private val nodes = listOf("A", "B").map { Proxy(it, it, "", "", 0, false) }
    private val group = QuickGroup("Group", "A", true, nodes)
    private val tests = mutableListOf<Pair<String, String?>>()
    private val patches = mutableListOf<Pair<String, String>>()
    private val changes = mutableListOf<Triple<String, String, Boolean>>()
    private var accept = true
    private val actions = QuickGroupActions(
        select = { name, node -> patches += name to node; accept },
        test = { group, node -> tests += group to node },
        selected = { previous, node, ok -> changes += Triple(previous, node, ok) },
    )

    @Test fun openingOrStaleAndReadOnlyActionsDoNotTouchTheCore() = runTest {
        assertTrue(actions.apply("Group", null, GroupAction.Load))
        assertTrue(actions.apply("Group", group, GroupAction.Select("A")))
        assertFalse(actions.apply("Other", group, GroupAction.Select("B")))
        assertFalse(actions.apply("Group", group, GroupAction.Select("C")))
        assertFalse(actions.apply("Group", group.copy(selectable = false), GroupAction.Select("B")))
        assertFalse(actions.apply("Other", group, GroupAction.Test()))
        assertFalse(actions.apply("Group", group, GroupAction.Test("C")))
        assertTrue(tests.isEmpty() && patches.isEmpty() && changes.isEmpty())
    }

    @Test fun selectingPropagatesOnlyTheActualPatchResult() = runTest {
        accept = false
        assertFalse(actions.apply("Group", group, GroupAction.Select("B")))
        accept = true
        assertTrue(actions.apply("Group", group, GroupAction.Select("B")))
        assertEquals(listOf("Group" to "B", "Group" to "B"), patches)
        assertEquals(listOf(Triple("A", "B", false), Triple("A", "B", true)), changes)
        assertTrue(tests.isEmpty())
    }

    @Test fun onlyExplicitTestsInvokeTheNamedTarget() = runTest {
        assertTrue(actions.apply("Group", group, GroupAction.Test("B")))
        assertTrue(actions.apply("Group", group, GroupAction.Test()))
        assertEquals(listOf("Group" to "B", "Group" to null), tests)
        assertTrue(patches.isEmpty() && changes.isEmpty())
    }
}

package com.sdvsync.ui.policy

import org.junit.Assert.*
import org.junit.Test

class WorkspaceLayoutPolicyTest {
    @Test fun compactLargeTextUsesTwoRowsAndStackedActions() {
        assertTrue(WorkspaceLayoutPolicy.stackTopBar(320f, 1.6f))
        assertEquals(3, WorkspaceLayoutPolicy.tabColumns(320f, 1.6f))
        assertTrue(WorkspaceLayoutPolicy.stackActions(320f, 1.6f))
        Workspace.entries.forEach { workspace ->
            val rows = WorkspaceNavigationPolicy.tabs(workspace).chunked(WorkspaceLayoutPolicy.tabColumns(320f, 1.6f))
            assertEquals(listOf(3, 2), rows.map { it.size })
            assertEquals(WorkspaceNavigationPolicy.tabs(workspace), rows.flatten())
        }
    }

    @Test fun normalAndTabletWidthsPreserveAllFiveTabs() {
        assertEquals(5, WorkspaceLayoutPolicy.tabColumns(390f, 1f))
        assertFalse(WorkspaceLayoutPolicy.stackTopBar(800f, 1f))
        assertEquals(5, WorkspaceLayoutPolicy.tabColumns(800f, 1.6f))
        assertFalse(WorkspaceLayoutPolicy.stackActions(800f, 1.6f))
        assertEquals(3, WorkspaceLayoutPolicy.tabColumns(480f, 1.6f))
    }
}

package com.sdvsync.ui.policy

import org.junit.Assert.*
import org.junit.Test

class WorkspaceNavigationPolicyTest {
    @Test fun eachWorkspaceOwnsExactlyFiveUniqueRoutes() {
        assertEquals(15, WorkspaceTab.entries.map { it.route }.distinct().size)
        assertEquals(15, WorkspaceTab.entries.map { it.testTag }.distinct().size)
        Workspace.entries.forEach { workspace ->
            assertEquals(5, WorkspaceNavigationPolicy.tabs(workspace).size)
            assertTrue(WorkspaceNavigationPolicy.tabs(workspace).all { it.workspace == workspace })
        }
    }

    @Test fun invalidOrForeignRememberedTabsFallBackWithoutChangingWorkspace() {
        assertEquals(WorkspaceTab.LIBRARY, WorkspaceNavigationPolicy.rememberedTab(Workspace.LOCAL, "saves"))
        assertEquals(WorkspaceTab.EXPLORE, WorkspaceNavigationPolicy.rememberedTab(Workspace.DISCOVER, null))
        assertEquals(WorkspaceTab.SAVES, WorkspaceNavigationPolicy.rememberedTab(Workspace.STEAM, "unknown"))
        assertEquals(WorkspaceTab.PROFILES, WorkspaceNavigationPolicy.rememberedTab(Workspace.LOCAL, WorkspaceTab.PROFILES.route))
    }

    @Test fun legacyRequestsArePreservedAndUnknownDeepRoutesAreRejected() {
        for (route in listOf("home", "settings", "mods", "saves", "game_download"))
            assertEquals(route, WorkspaceNavigationPolicy.primaryRoute(route))
        assertEquals(WorkspaceTab.EXPLORE.route, WorkspaceNavigationPolicy.primaryRoute("discover"))
        assertNull(WorkspaceNavigationPolicy.primaryRoute("installed_mod/Other.Mod"))
        assertNull(WorkspaceNavigationPolicy.primaryRoute("download_queue"))
        assertNull(WorkspaceNavigationPolicy.primaryRoute(null))
    }
}

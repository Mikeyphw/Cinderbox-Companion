package com.sdvsync.ui.policy

import org.junit.Assert.*
import org.junit.Test

class PrimaryNavigationPolicyTest {
    @Test fun fiveDistinctRootsAndAllLegacyRoutesOwned() {
        assertEquals(5, PrimaryDestination.entries.size)
        assertEquals(5, PrimaryDestination.entries.map { it.route }.distinct().size)
        assertEquals(5, PrimaryDestination.entries.map { it.testTag }.distinct().size)
        PrimaryDestination.entries.forEach { root ->
            assertEquals(root, PrimaryNavigationPolicy.owner(root.route))
            assertFalse(PrimaryNavigationPolicy.tools(root).any { it.route == root.route })
        }
        val children = PrimaryDestination.entries.flatMap(PrimaryNavigationPolicy::tools)
        assertEquals(11, children.size)
        assertEquals(11, children.distinct().size)
        WorkspaceTab.entries.forEach { tab ->
            val root = checkNotNull(PrimaryNavigationPolicy.owner(tab.route))
            assertTrue(tab.route == root.route || tab in PrimaryNavigationPolicy.tools(root))
        }
    }

    @Test fun separateGameAndSavesAndNeverRestoreOverlay() {
        assertEquals(PrimaryDestination.GAME, PrimaryNavigationPolicy.owner(WorkspaceTab.ACCOUNT.route))
        assertEquals(PrimaryDestination.SAVES, PrimaryNavigationPolicy.owner(WorkspaceTab.CLOUD.route))
        assertEquals(PrimaryDestination.MODS, PrimaryNavigationPolicy.owner(WorkspaceTab.MOD_BACKUPS.route))
        assertEquals(PrimaryDestination.SAVES, PrimaryNavigationPolicy.owner(WorkspaceTab.SAVE_BACKUPS.route))
        for (route in listOf(null, "home", "settings", "login", "mod_detail/arbitrary", "download_queue")) {
            assertNull(PrimaryNavigationPolicy.owner(route))
            assertEquals("mods", PrimaryNavigationPolicy.startupRoute(route))
        }
        assertEquals(WorkspaceTab.SAVED.route, PrimaryNavigationPolicy.startupRoute(WorkspaceTab.SAVED.route))
        assertEquals("smapi_console", PrimaryNavigationPolicy.startupRoute("smapi_console"))
        assertEquals("smapi_console", WorkspaceNavigationPolicy.primaryRoute("smapi_console"))
    }

    @Test fun iconTargetsDontWrapAtPhoneWidths() {
        assertEquals(5, PrimaryNavigationPolicy.columns(320f))
        assertEquals(5, PrimaryNavigationPolicy.columns(240f))
        assertEquals(3, PrimaryNavigationPolicy.columns(239f))
    }
}

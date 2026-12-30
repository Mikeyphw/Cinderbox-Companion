package com.sdvsync.ui.viewmodels

import com.sdvsync.mods.*
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class LocalLibraryProjectionTest {
    private fun row(id: String, folder: String, author: String, enabled: Boolean) =
        InstalledMod(ModManifest(id, author, "1", id, ""), folder, "/fixture/$folder", enabled)
    private val rows = listOf(
        row("fixture.a", "Nested/A", "Zed", true),
        row("fixture.b", "Nested/.B", "Alfa", false),
        row("fixture.c", "Other/C", "Alfa", true))
    private val state = ModManagerState(installedMods = rows, isLoading = false, folderScope = "fixture")

    @Test fun visiblePendingMembershipAndWholeSubtreeCountsRemainConsistent() {
        val result = LocalLibraryProjection.project(state.copy(filter = ModFilter.ENABLED,
            pendingMembership = mapOf("fixture.b" to true)))
        assertEquals(rows.toSet(), result.mods.toSet())
        val group = result.folderProjection.rows.filterIsInstance<LocalFolderRow.Header>()
            .single { it.group.physicalPath == "Nested" }.group
        assertEquals(2, group.enabled)
        assertEquals(1, group.deployedEnabled)
        assertEquals(setOf("fixture.a", "fixture.b"), group.eligibleIds)
    }
    @Test fun fullSortReuseDoesNotChangeFilteredGroupMembership() {
        val input = state.copy(folderGrouping = LocalFolderGrouping.SORT, sortOrder = ModSortOrder.AUTHOR,
            groupBySort = true)
        val all = LocalLibraryProjection.project(input)
        val filtered = LocalLibraryProjection.project(input.copy(searchQuery = "fixture.b"))
        val allGroup = all.folderProjection.rows.filterIsInstance<LocalFolderRow.Header>()
            .single { it.group.label == "Alfa" }.group
        val filteredGroup = filtered.folderProjection.rows.filterIsInstance<LocalFolderRow.Header>().single().group
        assertEquals(allGroup.eligibleIds, filteredGroup.eligibleIds)
        assertEquals(2, filteredGroup.total)
        assertEquals(1, filteredGroup.matching)
    }
    @Test fun supersededWorkStopsAtCheckpoint() {
        var calls = 0
        val cancelled = IllegalStateException("cancel")
        val failure = runCatching {
            LocalLibraryProjection.project(state) { if (++calls == 3) throw cancelled }
        }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertEquals(3, calls)
    }
}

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
    @Test fun largeLibraryReusesNormalizedSearchAndSortAcrossQueries() {
        val inventory = (0 until 3000).map { i -> row("fixture.$i", "Group/Mod$i", "Author ${i % 20}", i % 2 == 0) }
        val input = state.copy(installedMods = inventory, sortOrder = ModSortOrder.AUTHOR,
            folderGrouping = LocalFolderGrouping.SORT, groupBySort = true)
        val cache = LocalLibraryProjection.Cache()
        val entry = cache.inventory(input)
        val catalog = entry.search {}
        val sorted = entry.sorted(input, input.sortOrder, emptySet()) {}
        for (query in listOf("fixture.1", "fixture.29", "author 5", "missing", "")) {
            val request = input.copy(searchQuery = query)
            assertEquals(LocalLibraryProjection.project(request), LocalLibraryProjection.project(request, cache))
            assertSame(catalog, cache.inventory(request).search {})
            assertSame(sorted, entry.sorted(request, input.sortOrder, emptySet()) {})
        }
        assertNotSame(entry, cache.inventory(input.copy(folderScope = "other")))
        val replaced = inventory.toMutableList().apply {
            this[0] = this[0].copy(manifest = this[0].manifest.copy(name = "Renamed"))
        }
        val changed = input.copy(installedMods = replaced, searchQuery = "renamed", searchFields = setOf(LocalSearchField.NAME))
        assertEquals(listOf(replaced[0]), LocalLibraryProjection.project(changed, cache).mods)
        assertNotSame(catalog, cache.inventory(changed).search {})
    }

    @Test fun cachedSortMatchesDirectFilteredSortForEveryOrder() {
        val inventory = rows + row("fixture.d", "Other/D", "ALFA", true)
        val filtered = inventory.filter { it.manifest.uniqueID != "fixture.b" }
        for (order in ModSortOrder.entries) for (reversed in listOf(false, true)) {
            val full = LocalModSortPolicy.project(inventory, inventory, order, reversed, true, emptyList(), emptySet())
            val direct = LocalModSortPolicy.project(filtered, inventory, order, reversed, true, emptyList(), emptySet())
            val cached = full.filtered(filtered.map { it.folderName }.toSet(), true)
            assertEquals(direct.mods, cached.mods)
            assertEquals(direct.sectionStarts, cached.sectionStarts)
        }
    }
}

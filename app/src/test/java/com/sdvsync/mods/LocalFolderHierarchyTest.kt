package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test

class LocalFolderHierarchyTest {
    private fun mod(id: String, path: String, enabled: Boolean = true, author: String = "Author",
        dependencies: List<ModDependency> = emptyList()) =
        InstalledMod(ModManifest(id, author, "1.0", id, "", dependencies = dependencies), path, "/Mods/$path", enabled)
    private fun project(all: List<InstalledMod>, matching: List<InstalledMod> = all,
        categories: Set<String> = emptySet(), grouping: LocalFolderGrouping = LocalFolderGrouping.PHYSICAL,
        pending: Map<String, Boolean> = emptyMap(), expansion: FolderExpansion = FolderExpansion(),
        search: Boolean = false, includeEmpty: Boolean = true, sections: Map<String,String> = emptyMap()) =
        LocalFolderHierarchy.project(all, matching, categories, grouping, pending, emptySet(), sections, expansion, search, includeEmpty)

    @Test fun nestedCountsIncludeHiddenFilteredAndUnambiguousOnly() {
        val a = mod("a", "Parent/Child/A")
        val b = mod("b", "Parent/.B", false)
        val d1 = mod("dup", "Parent/Child/D1")
        val d2 = mod("dup", "Outside/D2")
        val rows = project(listOf(a,b,d1,d2), listOf(a), pending = mapOf("b" to true), search = true, includeEmpty = false).rows
        val groups = rows.filterIsInstance<LocalFolderRow.Header>().map { it.group }
        val parent = groups.single { it.physicalPath == "Parent" }
        assertEquals(3,parent.total)
        assertEquals(3,parent.enabled)
        assertEquals(2,parent.deployedEnabled)
        assertEquals(1,parent.matching)
        assertEquals(setOf("a","b"), parent.eligibleIds)
        assertEquals(2,parent.eligibleEnabled)
        assertEquals(listOf("Parent","Parent/Child"),groups.map { it.physicalPath })
    }

    @Test fun collapsedFoldersDoNotHideRootModsAndSearchingRevealsAncestors() {
        val leaf = mod("leaf","A/B/Mod")
        val root = mod("root","Root")
        val expansion = FolderExpansion(false)
        val collapsed = project(listOf(leaf,root), expansion = expansion)
        assertEquals(listOf(root), collapsed.visibleMods)
        assertEquals(1,collapsed.rows.filterIsInstance<LocalFolderRow.Header>().size)
        val search = project(listOf(leaf,root), listOf(leaf), expansion = expansion, search = true)
        assertEquals(listOf(leaf),search.visibleMods)
        assertTrue(search.rows.filterIsInstance<LocalFolderRow.Header>().all { it.group.expanded })
        assertFalse(expansion.expanded("physical:A"))
    }

    @Test fun emptyCategoryAndRootViewHaveStableSeparateKeys() {
        val root = mod("root","Root")
        val view = project(listOf(root), categories = setOf("Empty", "Empty/Nested"))
        assertEquals(listOf("physical:Empty", "physical:Empty/Nested"),
            view.rows.filterIsInstance<LocalFolderRow.Header>().map { it.group.key })
        assertEquals(listOf(root),view.visibleMods)
        assertTrue(view.rows.filterIsInstance<LocalFolderRow.Header>().all { it.group.total == 0 })
    }

    @Test fun virtualGroupsShareNoPhysicalPathAndUseFullScope() {
        val a = mod("a","A/A",author="Author")
        val b = mod("b","B/B",author="author")
        val header = project(listOf(a,b), listOf(a), grouping=LocalFolderGrouping.AUTHOR).rows
            .filterIsInstance<LocalFolderRow.Header>().single().group
        assertNull(header.physicalPath)
        assertEquals(setOf("a","b"), header.eligibleIds)
        assertEquals(1,header.matching)
    }

    @Test fun sortSectionIncludesFilteredMembersFromFullSortedCatalog() {
        val a=mod("a","A")
        val b=mod("b","B")
        val group=project(listOf(a,b),listOf(b),grouping=LocalFolderGrouping.SORT,
            sections=mapOf("A" to "Author")).rows.filterIsInstance<LocalFolderRow.Header>().single().group
        assertEquals(setOf("a","b"), group.eligibleIds)
        assertEquals(1, group.matching)
    }

    @Test fun dependencyGroupingUsesOptimisticProviderMembership() {
        val provider=mod("base","Base",false)
        val pack=mod("pack","Pack",dependencies=listOf(ModDependency("base")))
        val groups=project(listOf(provider,pack), grouping=LocalFolderGrouping.DEPENDENCIES,
            pending=mapOf("base" to true)).rows.filterIsInstance<LocalFolderRow.Header>()
        assertTrue(groups.any { it.group.label=="Required mods enabled" && it.group.eligibleIds==setOf("pack") })
    }

    @Test fun categoryPostimageRetainsEmptyDescendantsAndNeverInventsModAssets() {
        val before=setOf("A","A/Empty","Other")
        val result=InventoryIndexPolicy.categoryPostimage(before,listOf(ProfileFolderMove("A","Renamed")))
        assertEquals(setOf("Renamed","Renamed/Empty","Other"),result)
        assertEquals(setOf("Renamed","Other"),InventoryIndexPolicy.categoryPostimage(result,listOf(ProfileFolderMove("Renamed/Empty",""))))
        assertEquals(setOf("Renamed","Other"), InventoryIndexPolicy.validCategories(result, setOf("Renamed/Empty")))
    }
    @Test fun scopedPhysicalMoveRefusesDuplicateSelectionButNotUnrelatedDuplicates() {
        val selected=mod("one","Parent/One")
        val all=listOf(selected,mod("dup","A/Dup"),mod("dup","B/Dup"))
        val categories=listOf("Parent","Target","A","B")
        val request=OrganizationRequest(OrganizationAction.MOVE,setOf("one"),destinationCategory="Target",
            expectedPaths=mapOf("one" to "Parent/One"))
        val (_,moves)=ModOrganization.plan(request,all,categories)
        assertEquals(listOf(ProfileFolderMove("Parent/One","Target/One")),moves)
        assertTrue(runCatching { ModOrganization.plan(request.copy(selectedIds=setOf("dup"),expectedPaths=emptyMap()),all,categories) }.isFailure)
        assertTrue(runCatching { ModOrganization.plan(request.copy(expectedPaths=mapOf("one" to "Old/One")),all,categories) }.isFailure)
    }
}

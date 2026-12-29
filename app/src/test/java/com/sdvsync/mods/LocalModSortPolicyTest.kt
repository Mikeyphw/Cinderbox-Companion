package com.sdvsync.mods

import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class LocalModSortPolicyTest {
    private fun mod(id: String, name: String = id, author: String = "Dev", folder: String = id,
                    enabled: Boolean = true, pack: String? = null, config: Boolean? = null,
                    size: Long = 0, modified: Long = 0) = InstalledMod(
        ModManifest(name, author, "1", id, "", contentPackFor = pack?.let { ContentPackFor(it) }),
        folder, "", enabled, installedAt = modified, fileSize = size, hasConfig = config
    )
    private fun order(rows: List<InstalledMod>, sort: ModSortOrder, reverse: Boolean = false,
                      group: Boolean = false, issues: List<ModCompatibilityIssue> = emptyList(),
                      updates: Set<String> = emptySet(), all: List<InstalledMod> = rows,
                      dates: Map<String, Long> = emptyMap()) =
        LocalModSortPolicy.project(rows, all, sort, reverse, group, issues, updates, dates)
    private fun LocalModSortResult.ids() = mods.map { it.manifest.uniqueID }

    @Test fun nameAndIdCanReverseWhileTiesStayDeterministic() {
        val rows = listOf(mod("z", "a", folder = "Z2"), mod("z", "A", folder = "Z1"), mod("b", "B"))
        assertEquals(listOf("Z1", "Z2", "b"), order(rows, ModSortOrder.NAME).mods.map { it.folderName })
        assertEquals(listOf("b", "Z1", "Z2"), order(rows, ModSortOrder.NAME, true).mods.map { it.folderName })
        assertEquals(listOf("b", "z", "z"), order(rows, ModSortOrder.ID).ids())
        assertEquals(order(rows, ModSortOrder.ID), order(rows.reversed(), ModSortOrder.ID))
    }

    @Test fun groupedAuthorsAreCaseInsensitiveAndUnknownLast() {
        val rows = listOf(mod("b", author = "alice"), mod("a", author = "Alice"),
            mod("c", author = "Bob"), mod("d", author = ""))
        val sorted = order(rows, ModSortOrder.AUTHOR, true, true)
        assertEquals(listOf("c", "a", "b", "d"), sorted.ids())
        assertEquals(mapOf("c" to "Bob", "a" to "Alice", "d" to "Unknown author"), sorted.sectionStarts)
    }

    @Test fun statusAndTypeFollowCachedState() {
        val host = mod("host", enabled = false)
        val pack = mod("pack", pack = "host")
        val rows = listOf(host, pack)
        assertEquals(listOf("pack", "host"), order(rows, ModSortOrder.STATUS).ids())
        assertEquals(listOf("host", "pack"), order(rows, ModSortOrder.STATUS, true).ids())
        assertEquals(listOf("host", "pack"), order(rows, ModSortOrder.TYPE).ids())
        assertEquals(listOf("pack", "host"), order(rows, ModSortOrder.TYPE, true).ids())
        assertEquals(listOf("host", "pack"), order(listOf(host.copy(enabled = true), pack), ModSortOrder.STATUS).ids())
    }

    @Test fun targetsResolveFromUnfilteredCatalogAndNeverMergeDistinctIds() {
        val host = mod("framework", name = "Content Patcher")
        val other = mod("other", name = "Content Patcher")
        val rows = listOf(mod("a", pack = "FRAMEWORK"), mod("b", pack = "framework"),
            mod("c", pack = "other"), mod("d", pack = "missing"), mod("e"))
        val result = order(rows, ModSortOrder.TARGET, group = true, all = rows + host + other)
        assertEquals(listOf("a", "b", "c", "d", "e"), result.ids())
        assertEquals(4, result.sectionStarts.size)
        assertEquals("Content Patcher (FRAMEWORK)", result.sectionStarts["a"])
        assertEquals("Content Patcher (other)", result.sectionStarts["c"])
        assertEquals("missing", result.sectionStarts["d"])
        assertEquals("No content pack target", result.sectionStarts["e"])
    }

    @Test fun compatibilityPrioritizesBlockersThenWarningsAndUpdatesAreCaseInsensitive() {
        val rows = listOf(mod("a"), mod("b"), mod("c"))
        val issues = listOf(ModCompatibilityIssue("c", "warning", false, "C"),
            ModCompatibilityIssue("b", "warning", false, "B"), ModCompatibilityIssue("b", "blocker", true, "B"))
        assertEquals(listOf("b", "c", "a"), order(rows, ModSortOrder.COMPATIBILITY, issues = issues).ids())
        assertEquals(listOf("a", "c", "b"), order(rows, ModSortOrder.COMPATIBILITY, true, issues = issues).ids())
        assertEquals(listOf("c", "a", "b"), order(rows, ModSortOrder.UPDATE, updates = setOf("C")).ids())
    }

    @Test fun unavailableSizesDatesAndConfigsAlwaysSortLast() {
        val rows = listOf(mod("a", config = null), mod("b", config = false, size = 4, modified = 20),
            mod("c", config = true, size = 10, modified = 10))
        assertEquals(listOf("c", "b", "a"), order(rows, ModSortOrder.SIZE).ids())
        assertEquals(listOf("b", "c", "a"), order(rows, ModSortOrder.SIZE, true).ids())
        assertEquals(listOf("b", "c", "a"), order(rows, ModSortOrder.MODIFIED).ids())
        assertEquals(listOf("c", "b", "a"), order(rows, ModSortOrder.MODIFIED, true).ids())
        assertEquals(listOf("c", "b", "a"), order(rows, ModSortOrder.CONFIG).ids())
        assertEquals(listOf("b", "c", "a"), order(rows, ModSortOrder.CONFIG, true).ids())
        assertEquals(listOf("c", "b", "a"), order(rows, ModSortOrder.INSTALLED, dates = mapOf("b" to 5L, "c" to 10L)).ids())
    }

    @Test fun sortingDoesNotModifyInputOrGroupUnsupportedCriteria() {
        val rows = listOf(mod("z"), mod("a"))
        assertTrue(order(rows, ModSortOrder.NAME, group = true).sectionStarts.isEmpty())
        assertEquals(listOf("z", "a"), rows.map { it.manifest.uniqueID })
        assertEquals(emptyList<InstalledMod>(), order(emptyList(), ModSortOrder.TARGET, group = true).mods)
    }
}

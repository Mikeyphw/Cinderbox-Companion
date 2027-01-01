package com.sdvsync.rootprofiles

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModProfile
import org.junit.Assert.*
import org.junit.Test

class RootProfilePlanTest {
    private fun mod(id: String, folder: String = id, root: String = "/storage/emulated/0/StardewValley/desktop/Mods",
                    deps: List<ModDependency> = emptyList()) =
        InstalledMod(ModManifest(id, "Test", "1.0.0", id, "", dependencies = deps),
            folder, "$root/$folder", !folder.substringAfterLast('/').startsWith("."))
    private fun plan(ids: Set<String>, vararg mods: InstalledMod) =
        RootProfilePlan.from(ModProfile("Test", ids), mods.toList())

    @Test fun hiddenNestedModsAndRequiredDependenciesUseRelativePaths() {
        val result = plan(setOf("PACK"), mod("Pack", "Packs/.Pack", deps = listOf(ModDependency("Base"))), mod("Base", ".Base"))
        assertEquals(listOf("base" to ".Base", "pack" to "Packs/.Pack"), result.rows)
        assertEquals(setOf("base"), result.automaticallyIncluded)
        assertTrue(result.encode().toString(Charsets.UTF_8).endsWith("pack\tPacks/.Pack\n"))
        assertTrue(result.encode().toString(Charsets.UTF_8).startsWith("CBROOT04\t1\t"))
    }

    @Test fun rejectsWrongGameRootAndInvalidRelativePaths() {
        for (item in listOf(mod("a", "../a"), mod("a", "a\tb"), mod("a", root = "/sdcard/StardewValley/mobile/Mods"))) {
            assertTrue(runCatching { plan(setOf("a"), item) }.isFailure)
        }
    }

    @Test fun rejectsMissingAndDuplicateDependenciesAndOverlappingRoots() {
        assertTrue(runCatching { plan(setOf("a"), mod("a", deps = listOf(ModDependency("missing")))) }.isFailure)
        assertTrue(runCatching { plan(setOf("a"), mod("a"), mod("A", "Other")) }.isFailure)
        assertTrue(runCatching { plan(setOf("a", "b"), mod("a", "Parent"), mod("b", "Parent/Child")) }.isFailure)
    }
}

package com.sdvsync.rootprofiles

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModProfile
import org.junit.Assert.*
import org.junit.Test

class RootWorkspacePolicyTest {
    private fun mod(id: String, deps: List<ModDependency> = emptyList()) =
        InstalledMod(ModManifest(id, "Test", "1.0", id, "", dependencies = deps),
            ".$id", "/storage/emulated/0/StardewValley/desktop/Mods/.$id", false)
    @Test fun selectsAndEditsLogicalProfilesWithoutChangingStock() {
        val a = ModProfile("A", setOf("base"))
        val b = ModProfile("B", emptySet())
        val inventory = listOf(mod("base"), mod("pack", listOf(ModDependency("base"))))
        val initial = RootWorkspacePolicy.select(RootWorkspaceSelection(enabled = true), a, inventory)
        val edited = RootWorkspacePolicy.edit(initial, a, inventory, mapOf("pack" to true))
        assertEquals(setOf("base", "pack"), edited.profile(listOf(a,b))?.enabledModIds)
        val switched = RootWorkspacePolicy.select(edited,b,inventory)
        assertEquals(emptySet<String>(), switched.profile(listOf(a,b))?.enabledModIds)
        assertEquals(setOf("base","pack"), RootWorkspacePolicy.select(switched,a,inventory).profile(listOf(a,b))?.enabledModIds)
        val disabled = RootWorkspacePolicy.edit(edited, a, inventory, mapOf("base" to false))
        assertEquals(emptySet<String>(), disabled.profile(listOf(a,b))?.enabledModIds)
        assertEquals(setOf("base"),a.enabledModIds)
        assertTrue(inventory.none { it.enabled })
    }
    @Test fun rejectsMissingDependenciesAndDuplicateIdentity() {
        val a = ModProfile("A", emptySet())
        val initial = RootWorkspaceSelection(enabled = true, selectedId = a.id)
        assertTrue(runCatching { RootWorkspacePolicy.edit(initial,a,listOf(mod("pack",listOf(ModDependency("missing")))),mapOf("pack" to true)) }.isFailure)
        assertTrue(runCatching { RootWorkspacePolicy.edit(initial,a,listOf(mod("base"),mod("base")),mapOf("base" to true)) }.isFailure)
    }
    @Test fun progressIsBoundedAndActivationIsExplicit() {
        val progress = RootOperationProgress().event("progress","14:28:one.mod")
        assertEquals(50,progress.percent)
        assertEquals(progress,progress.event("progress","29:28:bad"))
        assertEquals("Activating isolated profile",progress.event("phase","activating").detail)
        assertEquals("Copying · 100 entries · 2 MiB",progress.event("files","copy:100:2097152").detail)
    }
}

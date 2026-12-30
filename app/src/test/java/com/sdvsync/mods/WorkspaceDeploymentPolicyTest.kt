package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test

class WorkspaceDeploymentPolicyTest {
    private fun mod(id: String, enabled: Boolean = false, deps: List<ModDependency> = emptyList()) =
        InstalledMod(ModManifest(id, "Fixture", "1.0", id, "", dependencies = deps),
            if (enabled) id else ".$id", "/mods/$id", enabled)

    @Test fun switchesOnlyDifferencesWithRequiredClosure() {
        val mods = listOf(mod("base", true), mod("old", true), mod("new", deps = listOf(ModDependency("base"))))
        val result = WorkspaceDeploymentPolicy.difference(mods, setOf("new"))
        assertEquals(mapOf("old" to false, "new" to true), result.changes)
        assertEquals(setOf("base"), result.unchangedPrerequisites)
        assertTrue(result.errors.isEmpty())
    }

    @Test fun missingRootStaysDesiredAndIndependentModDeploys() {
        val mods = listOf(mod("good"), mod("bad", deps = listOf(ModDependency("missing"))))
        val desired = WorkspaceDeploymentPolicy.gesture(mods, emptySet(), mapOf("bad" to true, "good" to true))
        assertEquals(setOf("bad", "good"), desired)
        val result = WorkspaceDeploymentPolicy.difference(mods, desired)
        assertEquals(mapOf("good" to true), result.changes)
        assertTrue(result.errors.containsKey("bad"))
    }

    @Test fun disableCascadeAndUndoSnapshotIncludeDependents() {
        val mods = listOf(mod("base", true), mod("pack", true, listOf(ModDependency("base"))), mod("other", true))
        val prior = setOf("base", "pack", "other", "uninstalled")
        val staged = WorkspaceDeploymentPolicy.gesture(mods, prior, mapOf("base" to false))
        assertEquals(setOf("other", "uninstalled"), staged)
        val restored = WorkspaceDeploymentPolicy.difference(mods, prior)
        assertTrue(restored.changes.isEmpty())
        assertTrue(restored.errors.containsKey("uninstalled"))
    }

    @Test fun unresolvedEnabledRootDoesNotDisableUnrelatedExistingLoadout() {
        val mods = listOf(mod("bad", true, listOf(ModDependency("missing"))), mod("good"))
        val result = WorkspaceDeploymentPolicy.difference(mods, setOf("bad", "good"))
        assertEquals(mapOf("good" to true), result.changes)
        assertTrue(result.errors.containsKey("bad"))
    }

    @Test fun settledProfileNeverTouchesUnchangedPhysicalFolders() {
        val result = WorkspaceDeploymentPolicy.difference(listOf(mod("base", true), mod("pack", true,
            listOf(ModDependency("base")))), setOf("pack", "base"))
        assertTrue(result.changes.isEmpty())
        assertTrue(result.unchangedPrerequisites.isEmpty())
        assertTrue(result.errors.isEmpty())
    }
}

package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RequiredDependencyGraphTest {
    private fun mod(id: String, enabled: Boolean = false, deps: List<ModDependency> = emptyList(),
                    pack: ContentPackFor? = null, version: String = "1.0", path: String = if (enabled) id else ".$id") =
        InstalledMod(ModManifest(id, "Fixture", version, id, "", dependencies = deps, contentPackFor = pack),
            path, "/mods/$path", enabled)

    @Test fun enablingContentPackClosesRequiredEdgesOnlyAndOrdersPhysicalMoves() {
        val mods = listOf(mod("pack", pack = ContentPackFor("HOST", "1.0")),
            mod("host", deps = listOf(ModDependency("base"), ModDependency("optional", isRequired = false))),
            mod("base"), mod("optional"))
        val result = RequiredDependencyGraph(mods).resolve(mapOf("PACK" to true))
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("base", "host", "pack"), result.changes.keys.toList())
        val plan = RequiredDependencyGraph.plan(ModProfile("Default", emptySet()), mods, result.changes)
        assertEquals(listOf("base", "host", "pack"), plan.preview.steps.map { it.uniqueId })
        assertEquals(setOf("base", "host", "pack"), plan.target.enabledModIds)
    }

    @Test fun optionalProviderIsNotEnabledButActiveVersionConflictIsRejected() {
        val addon = mod("addon", deps = listOf(ModDependency("optional", "2.0", false)))
        val optional = mod("optional", version = "1.0")
        assertEquals(mapOf("addon" to true), RequiredDependencyGraph(listOf(addon, optional)).resolve(mapOf("addon" to true)).changes)
        val active = optional.copy(enabled = true, folderName = "optional")
        assertTrue(RequiredDependencyGraph(listOf(addon, active)).resolve(mapOf("addon" to true)).errors.containsKey("addon"))
        assertEquals(mapOf("addon" to true), RequiredDependencyGraph(listOf(addon, active))
            .resolve(mapOf("addon" to true), targetOnly = true).changes)
    }

    @Test fun disablingIncludesTransitiveDependentsButKeepsUnneededPrerequisites() {
        val mods = listOf(mod("base", true), mod("host", true, listOf(ModDependency("base"))),
            mod("pack", true, pack = ContentPackFor("host")), mod("optional", true, listOf(ModDependency("host", isRequired = false))))
        val result = RequiredDependencyGraph(mods).resolve(mapOf("host" to false))
        assertEquals(listOf("pack", "host"), result.changes.keys.toList())
        assertTrue(result.changes.values.none { it })
    }

    @Test fun badRootIsScopedAndDuplicateMinimumsAreConservative() {
        val mods = listOf(mod("bad", deps = listOf(ModDependency("host", "1.0"), ModDependency("HOST", "2.0"))),
            mod("missing", deps = listOf(ModDependency("not-installed"))), mod("good"), mod("host"),
            mod("dup"), mod("dup", path = ".another"), mod("needsdup", deps = listOf(ModDependency("dup"))))
        val result = RequiredDependencyGraph(mods).resolve(mapOf("bad" to true, "missing" to true, "good" to true, "needsdup" to true))
        assertEquals(mapOf("good" to true), result.changes)
        assertEquals(setOf("bad", "missing", "needsdup"), result.errors.keys)
        assertTrue(result.errors.getValue("bad").contains("2.0"))
    }

    @Test fun cyclesDoNotRecurseAndDisablePriorityIsDeterministic() {
        val a = mod("a", true, listOf(ModDependency("b")))
        val b = mod("b", true, listOf(ModDependency("a")))
        val g = RequiredDependencyGraph(listOf(a, b))
        assertTrue(g.resolve(mapOf("a" to true)).errors.getValue("a").contains("cycle"))
        assertEquals(mapOf("a" to false, "b" to false), g.resolve(mapOf("b" to false, "a" to true)).changes)
        val disabled = RequiredDependencyGraph(listOf(a.copy(enabled = false, folderName = ".a"), b))
        assertTrue(disabled.resolve(mapOf("b" to false, "a" to true)).errors.containsKey("a"))
    }

    @Test fun deepChainIsIterativeAndLegacySuffixIsReversible() {
        val mods = (0 until 2000).map { i -> mod("m$i", deps = if (i == 1999) emptyList() else listOf(ModDependency("m${i + 1}"))) }
        val result = RequiredDependencyGraph(mods).resolve(mapOf("m0" to true))
        assertEquals(2000, result.changes.size)
        assertEquals("m1999", result.changes.keys.first())
        assertEquals("m0", result.changes.keys.last())
        assertEquals("Category/Legacy", ModTreePaths.membershipToggle("Category/Legacy.disabled", true))
        assertTrue(ModTreePaths.membershipPair("Category/Legacy", "Category/Legacy.disabled"))
        assertFalse(ModTreePaths.membershipPair("Category/Legacy", "Other/Legacy.disabled"))
    }

    @Test fun scopedRenamePreservesAssetsAndExactLegacyUndo() {
        val root = Files.createTempDirectory("cb-ux02").toFile()
        try {
            val mods = File(root, "Mods").apply { mkdir() }
            val folder = File(mods, "Legacy.disabled").apply { mkdir() }
            File(folder, "manifest.json").writeText("""{"Name":"Legacy","Author":"Fixture","Version":"1.0","UniqueID":"test.legacy","Description":""}""")
            // A sparse file exceeds the recursive tree-hash byte budget; a rename does not read it.
            java.io.RandomAccessFile(File(folder, "asset.bin"), "rw").use { it.setLength(1024L * 1024 * 1024 + 1) }
            val engine = ModBulkTransaction(File(root, "private"), mods,
                manifestParser = { ModManifest("Legacy", "Fixture", "1.0", "test.legacy", "") })
            val fp = "a".repeat(64)
            val review = engine.review(listOf(ProfileFolderMove("Legacy.disabled", "Legacy")), fp, BulkMoveKind.PROFILE_MEMBERSHIP)
            assertEquals(1, engine.applyOrganization(review, fp))
            val undo = engine.reviewUndo(fp)
            assertEquals(listOf(ProfileFolderMove("Legacy", "Legacy.disabled")), undo.moves)
            assertEquals(1, engine.applyOrganization(undo, fp))
            assertEquals(1024L * 1024 * 1024 + 1, File(folder, "asset.bin").length())
        } finally { root.deleteRecursively() }
    }
    @Test fun wholeLargeProfileIncludesSharedPrerequisitesAndOptionalParticipants() {
        val mods = listOf(mod("base", true), mod("optional", true)) + (0 until 3000).map { i ->
            mod("addon$i", deps = listOf(ModDependency("base"), ModDependency("optional", "1.0", false)))
        }
        val graph = RequiredDependencyGraph(mods)
        val desired = mods.drop(1).map { it.manifest.uniqueID }.toSet()
        val result = WorkspaceDeploymentPolicy.difference(mods, desired, graph)
        assertTrue(result.errors.isEmpty())
        assertEquals(3000, result.changes.size)
        assertEquals(desired + "base", result.resolvedEnabled)
        assertTrue(result.unchangedPrerequisites.contains("base"))
        val enabled = mods.map { it.copy(enabled = true, folderName = it.folderName.removePrefix(".")) }
        val noChange = WorkspaceDeploymentPolicy.difference(enabled, desired)
        assertTrue(noChange.changes.isEmpty())
        assertEquals(desired + "base", noChange.resolvedEnabled)
    }

    @Test fun invalidWholeTargetRetainsPerRootErrorsAndPartialResolution() {
        val mods = listOf(mod("good"), mod("bad", deps = listOf(ModDependency("missing"))),
            mod("a", deps = listOf(ModDependency("b"))), mod("b", deps = listOf(ModDependency("a"))))
        val result = RequiredDependencyGraph(mods).resolve(mapOf("good" to true, "bad" to true, "a" to true), targetOnly = true)
        assertEquals(mapOf("good" to true), result.changes)
        assertEquals(setOf("bad", "a"), result.errors.keys)
        assertEquals(setOf("good"), result.resolvedEnabled)
    }
}

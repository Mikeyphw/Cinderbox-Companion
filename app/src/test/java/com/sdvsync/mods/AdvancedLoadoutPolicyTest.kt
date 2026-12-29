package com.sdvsync.mods

import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModProfile
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AdvancedLoadoutPolicyTest {
    private fun mod(id: String, enabled: Boolean = true, version: String = "1.0",
                    deps: List<ModDependency> = emptyList(), pack: ContentPackFor? = null): InstalledMod =
        InstalledMod(ModManifest(id, "Fixture", version, id, "", dependencies = deps, contentPackFor = pack),
            if (enabled) id else ".$id", "/mods/$id", enabled)

    @Test fun requiredLoaderNeverEntersLoadoutClosure() {
        val a = mod("a", deps = listOf(ModDependency("SMAPI", "999.0")))
        val plan = AdvancedLoadoutPolicy.plan(ModProfile("Loader", setOf("a")), listOf(a), true, false)
        assertTrue(plan.canSwitch)
        assertEquals(setOf("a"), plan.target.enabledModIds)
        assertTrue(plan.missing.isEmpty())
    }

    @Test fun largeLoadoutClosureAndUndoReceiptRetainAllIds() {
        val count = 1500
        val before = (0 until count).map { i -> mod("mod.$i",
            deps = if (i + 1 == count) emptyList() else listOf(ModDependency("mod.${i + 1}"))) }
        val full = AdvancedLoadoutPolicy.plan(ModProfile("Full", setOf("mod.0")), before, true, false)
        assertTrue(full.canSwitch)
        assertEquals(count, full.target.enabledModIds.size)
        val empty = AdvancedLoadoutPolicy.plan(ModProfile("Empty", emptySet()), before, false, false)
        assertTrue(empty.canSwitch)
        assertEquals(count, empty.preview.steps.size)
        val root = Files.createTempDirectory("large-profile-receipt").toFile()
        try {
            val store = ProfileSwitchStore(root, File(root, "Mods"))
            val receipt = store.prepare(before, empty)
            assertEquals(count, receipt.oldIds.size)
            assertEquals(receipt, store.read())
        } finally { root.deleteRecursively() }
    }

    @Test fun closureIncludesDisabledProvidersRecursivelyButNotOptional() {
        val pack = mod("pack", pack = ContentPackFor("framework"))
        val framework = mod("framework", false, deps = listOf(ModDependency("base"), ModDependency("optional", isRequired = false)))
        val base = mod("base", false)
        val plan = AdvancedLoadoutPolicy.plan(ModProfile("Pack", setOf("PACK")), listOf(pack,framework,base), true, false)
        assertEquals(setOf("framework","base"), plan.included)
        assertEquals(setOf("pack","framework","base"), plan.target.enabledModIds)
        assertTrue(plan.canSwitch)
        assertEquals(2, plan.preview.steps.size)
    }

    @Test fun omittedMissingRootIsExplicitButRequiredMissingIsRetained() {
        val a = mod("a", deps = listOf(ModDependency("provider")))
        val profile = ModProfile("Loadout", setOf("a","optionalmissing"))
        val plan = AdvancedLoadoutPolicy.plan(profile, listOf(a), true, true)
        assertEquals(setOf("optionalmissing"), plan.omitted)
        assertEquals(setOf("provider"), plan.missing)
        assertTrue(plan.canSwitch)
        assertEquals(setOf("a","optionalmissing"), profile.enabledModIds)
    }

    @Test fun cyclesDuplicatesAndInsufficientVersionsWarnButUnsafeFolderCollisionBlocksSwitch() {
        val a = mod("a", deps = listOf(ModDependency("b", "2.0")))
        val b = mod("b", deps = listOf(ModDependency("a")))
        val plan = AdvancedLoadoutPolicy.plan(ModProfile("Cycle", setOf("a")), listOf(a,b), true,false)
        assertTrue(plan.canSwitch)
        assertTrue(plan.issues.any { it.contains("cycle") })
        assertTrue(plan.issues.any { it.contains("requires b") })
        val dup = AdvancedLoadoutPolicy.plan(ModProfile("Duplicate", setOf("a")), listOf(a,a.copy(folderName="another")), true,false)
        assertEquals(setOf("a"), dup.ambiguous)
        assertTrue(dup.canSwitch)
        assertTrue(dup.preview.issues.any { it.message.contains("Duplicate SMAPI UniqueID") && !it.blocking })
        val unsafe = AdvancedLoadoutPolicy.plan(ModProfile("Collision", setOf("a")), listOf(
            a.copy(folderName = ".occupied", enabled = false), mod("b").copy(folderName = "occupied")
        ), false, false)
        assertFalse(unsafe.canSwitch)
    }

    @Test fun profileComparisonIsCaseInsensitiveAndSaveIdentityRejectsTraversal() {
        val a = ModProfile("A", setOf("Shared","One"))
        val b = ModProfile("B", setOf("shared","Two"))
        assertEquals(LoadoutComparison(setOf("one"), setOf("two"), 1), AdvancedLoadoutPolicy.compare(a,b))
        assertTrue(AdvancedLoadoutPolicy.validSaveName("Farm_123456"))
        listOf("../Farm", ".", "/save", "a/b", "a\\b").forEach { assertFalse(AdvancedLoadoutPolicy.validSaveName(it)) }
    }

    @Test fun durableSwitchWitnessMatchesExactPostimageOnly() {
        val root = Files.createTempDirectory("cbmod14-undo").toFile()
        try {
            val a = mod("a"); val b = mod("b", false)
            val before = listOf(a,b)
            val target = ModProfile("B", setOf("b"))
            val plan = AdvancedLoadoutPolicy.plan(target,before,false,false)
            assertTrue(plan.canSwitch)
            val receipt = ProfileSwitchStore(root, File(root,"Mods")).prepare(before,plan)
            assertEquals(receipt, ProfileSwitchStore(root, File(root,"Mods")).read())
            try { ProfileSwitchStore(root, File(root,"Other")).read(); fail("Different Mods root accepted") }
            catch (_: IllegalArgumentException) {}
            assertEquals("ORIGINAL_LOADOUT",receipt.status(before))
            val after = listOf(a.copy(enabled=false,folderName=".a"), b.copy(enabled=true,folderName="b"))
            assertEquals("UNDO_AVAILABLE",receipt.status(after))
            assertEquals(setOf("a"), receipt.rollbackProfile().enabledModIds)
            assertEquals("INVENTORY_CHANGED",receipt.status(listOf(after[0], after[1].copy(manifest=b.manifest.copy(version="2.0")))))
        } finally { root.deleteRecursively() }
    }

    @Test fun verifiedPostimagePreservesUntouchedRowsAndMetadata() {
        val a = mod("a").copy(folderName = "Category/a", folderPath = "/mods/Category/a",
            fileSize = 123L, installedAt = 456L, hasConfig = true)
        val b = mod("b")
        val before = listOf(a, b)
        val plan = AdvancedLoadoutPolicy.plan(ModProfile("Only B", setOf("b")), before, false, false)
        assertTrue(plan.canSwitch)
        val after = AdvancedLoadoutPolicy.postimage(before, plan.preview)
        assertEquals(a.copy(folderName = "Category/.a", folderPath = "/mods/Category/.a", enabled = false), after[0])
        assertSame(b, after[1])
        assertEquals(AdvancedLoadoutPolicy.afterFingerprint(before, plan.preview), ModCompatibility.fingerprint(after))
    }

    @Test fun privateConfigRestoreRetainsPreimageAndRefusesStaleReview() {
        val root = Files.createTempDirectory("cbmod14-config").toFile()
        try {
            val mods = File(root,"Mods").apply { mkdir() }
            val folder = File(mods,"a").apply { mkdir() }
            val config = File(folder,"config.json").apply { writeText("original") }
            val privateRoot = File(root,"private").apply { mkdir() }
            val profile = ModProfile("A", setOf("a"))
            val inventory = listOf(mod("a"))
            val vault = ProfileConfigVault(privateRoot,mods)
            val backup = vault.capture(profile,inventory)
            config.writeText("current")
            val review = vault.preview(backup.id,"a",inventory)
            config.writeText("changed after review")
            try { vault.restore(review,inventory); fail("Stale review accepted") } catch (_: IllegalStateException) {}
            assertEquals("changed after review",config.readText())
            val approved = vault.preview(backup.id,"a",inventory)
            vault.restore(approved,inventory)
            assertEquals("original", config.readText())
            val retained = vault.list().single { it.id != backup.id }
            assertEquals("Before config restore", retained.label)
            val undo = vault.preview(retained.id,"a",inventory)
            vault.restore(undo,inventory)
            assertEquals("changed after review",config.readText())
            vault.remove(backup.id)
            assertTrue(vault.list().none { it.id == backup.id })
            assertEquals("changed after review",config.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun configBackupRefusesLinksAndWrongInstalledVersion() {
        val root = Files.createTempDirectory("cbmod14-config-link").toFile()
        try {
            val mods = File(root,"Mods").apply { mkdir() }
            val folder = File(mods,"a").apply { mkdir() }
            val privateRoot = File(root,"private").apply { mkdir() }
            val outside = File(root,"outside.json").apply { writeText("outside") }
            val dest = File(folder,"config.json")
            val vault = ProfileConfigVault(privateRoot,mods)
            val profile = ModProfile("A",setOf("a"))
            Files.createSymbolicLink(dest.toPath(),outside.toPath())
            try { vault.capture(profile,listOf(mod("a"))); fail("Symlink accepted") } catch (_: IllegalStateException) {}
            Files.delete(dest.toPath())
            dest.writeText("safe")
            val backup = vault.capture(profile,listOf(mod("a")))
            try { vault.preview(backup.id,"a",listOf(mod("a",version="2.0"))); fail("Version mismatch accepted") }
            catch (_: IllegalStateException) {}
            assertEquals("outside",outside.readText())
        } finally { root.deleteRecursively() }
    }
}

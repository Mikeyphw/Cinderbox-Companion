package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test

class AdvancedUpdatePolicyTest {
    private fun mod(id: String, version: String = "1.0", deps: List<ModDependency> = emptyList(),
                    pack: ContentPackFor? = null, enabled: Boolean = true) =
        InstalledMod(ModManifest(id, "Test", version, id, "", dependencies = deps, contentPackFor = pack),
            "category/$id", "/mods/category/$id", enabled)
    private fun file(mod: InstalledMod, target: String = "2.0", fileId: String = "1") =
        UpdateFileSelection(AdvancedUpdatePolicy.key(mod.manifest.uniqueID), mod.manifest.version,
            target, mod.folderName, "10", fileId, "Test archive")
    private fun update(mod: InstalledMod, version: String = "2.0") =
        ModUpdateInfo(mod.manifest.uniqueID, mod.manifest.version, version, null, "nexus")
    private fun refuses(action: () -> Unit) {
        try { action(); fail("Expected refusal") } catch (_: IllegalStateException) {}
    }

    @Test fun bulkMatchingNeverGuessesBetweenAlternatesOrListings() {
        val original = mod("a")
        val local = original.copy(manifest = original.manifest.copy(updateKeys = listOf("Nexus:10")))
        fun remote(id: String, category: String = "MAIN") =
            RemoteModFile(id, "Pack", "2.0", 100, true, category, 0)
        assertEquals("10", AdvancedUpdatePolicy.uniqueListing(local))
        assertEquals("1", AdvancedUpdatePolicy.uniqueExactFile(local, "2.0", "10", listOf(remote("1")))?.fileId)
        assertNull(AdvancedUpdatePolicy.uniqueExactFile(local, "2.0", "10", listOf(remote("1"), remote("2"))))
        assertNull(AdvancedUpdatePolicy.uniqueExactFile(local, "2.0", "11", listOf(remote("1"))))
        assertNull(AdvancedUpdatePolicy.uniqueExactFile(local, "2.0", "10", listOf(remote("1", "ARCHIVED"))))
        assertNull(AdvancedUpdatePolicy.uniqueListing(local.copy(manifest = local.manifest.copy(updateKeys = listOf("Nexus:10", "Nexus:11")))))
    }

    @Test fun listingModVersionIsAHintNotArchiveProof() {
        assertEquals("2.0", AdvancedUpdatePolicy.listingTarget("1.0", "2.0", "2026.1", "2.0"))
        assertNull(AdvancedUpdatePolicy.listingTarget("1.0", "2.0", "2026.1", "3.0"))
        assertNull(AdvancedUpdatePolicy.listingTarget("2.0", null, "2026.1", "1.0"))
    }
    @Test fun loaderRequirementsDoNotBlockExactUpdateVerification() {
        val a = mod("a", deps = listOf(ModDependency("SMAPI", "999.0")))
        AdvancedUpdatePolicy.verify(listOf(a), file(a), listOf(a.manifest.copy(version = "2.0",
            minimumApiVersion = "999.0", contentPackFor = ContentPackFor("Pathoschild.SMAPI", "999.0"))))
    }

    @Test fun eligibleFiltersPinsDuplicatesStaleAndUnknown() {
        val a = mod("a"); val b = mod("b"); val c = mod("c"); val d = mod("d")
        assertEquals(listOf(a), AdvancedUpdatePolicy.eligible(listOf(a,b,c,c,d),
            listOf(update(a), update(b), update(c), update(d).copy(installedVersion = "0.1")), mapOf("b" to "1.0")))
        assertTrue(AdvancedUpdatePolicy.eligible(listOf(a), listOf(update(a, "unknown")), emptyMap()).isEmpty())
    }
    @Test fun orderKnownProvidersAndContentPacksFirst() {
        val base = mod("z"); val pack = mod("a", pack = ContentPackFor("z"))
        assertEquals(listOf("z", "a"), AdvancedUpdatePolicy.order(listOf(base, pack),
            listOf(file(pack, fileId = "2"), file(base))).map { it.uniqueId })
    }
    @Test fun cycleRefused() {
        val a = mod("a", deps = listOf(ModDependency("b")))
        val b = mod("b", deps = listOf(ModDependency("a")))
        refuses { AdvancedUpdatePolicy.order(listOf(a,b), listOf(file(a), file(b, fileId = "2"))) }
    }
    @Test fun exactArchiveIdentityAndVersionRequired() {
        val a = mod("a"); val f = file(a)
        val incoming = a.manifest.copy(version = "2.0")
        AdvancedUpdatePolicy.verify(listOf(a), f, listOf(incoming))
        refuses { AdvancedUpdatePolicy.verify(listOf(a), f, listOf(incoming.copy(version = "2.0.0"))) }
        refuses { AdvancedUpdatePolicy.verify(listOf(a), f, listOf(incoming.copy(uniqueID = "b"))) }
        refuses { AdvancedUpdatePolicy.verify(listOf(a), f, listOf(incoming, mod("b").manifest)) }
    }
    @Test fun dotRenameAndExistingBundleMembers() {
        val a = mod("a"); val b = mod("b")
        val f = file(a)
        val disabled = a.copy(folderName = ".category/.a", enabled = false)
        AdvancedUpdatePolicy.validateSource(listOf(disabled, b), f, emptyMap())
        val incoming = listOf(a.manifest.copy(version = "2.0"), b.manifest.copy(version = "2.0"))
        AdvancedUpdatePolicy.verify(listOf(disabled, b), f, incoming)
        refuses { AdvancedUpdatePolicy.verify(listOf(disabled, b), f, incoming, mapOf("b" to "1.0")) }
        assertTrue(AdvancedUpdatePolicy.targetPresent(listOf(disabled.copy(manifest = incoming.first())), f))
    }
    @Test fun nestedLegacyDisabledFolderRemainsSameLogicalDestination() {
        val original = mod("a").copy(folderName = "Category/Sub/a.disabled", enabled = false)
        val selection = file(original)
        AdvancedUpdatePolicy.validateSource(listOf(original.copy(folderName = "Category/Sub/.a")), selection, emptyMap())
        AdvancedUpdatePolicy.validateSource(listOf(original.copy(folderName = "Category/Sub/a")), selection, emptyMap())
        refuses { AdvancedUpdatePolicy.validateSource(listOf(original.copy(folderName = "Other/Sub/a")), selection, emptyMap()) }
        assertFalse(AdvancedUpdatePolicy.sameLogicalFolder("Category.disabled/a", "Category/a"))
    }

    @Test fun selectedCompanionFileCannotBeSilentlySatisfiedByBundle() {
        val a = mod("a"); val b = mod("b")
        refuses { AdvancedUpdatePolicy.verify(listOf(a,b), file(a),
            listOf(a.manifest.copy(version = "2.0"), b.manifest.copy(version = "2.0")),
            otherSelected = setOf("b")) }
    }

    @Test fun activeOptionalMinimumBlocksUnsafeReplacement() {
        val base = mod("base", "2.0")
        val addon = mod("addon", deps = listOf(ModDependency("base", "2.0", false)))
        refuses { AdvancedUpdatePolicy.verify(listOf(base, addon), file(base, "1.0"),
            listOf(base.manifest.copy(version = "1.0"))) }
    }

    @Test fun downgradeCannotBreakReverseDependency() {
        val base = mod("base", "2.0"); val addon = mod("addon", deps = listOf(ModDependency("base", "2.0")))
        val f = file(base, "1.0")
        refuses { AdvancedUpdatePolicy.verify(listOf(base, addon), f, listOf(base.manifest.copy(version = "1.0"))) }
        AdvancedUpdatePolicy.verify(listOf(base, addon.copy(enabled = false)), f, listOf(base.manifest.copy(version = "1.0")))
    }
    @Test fun actualIncomingPrereleaseAndMissingProviderBlock() {
        val a = mod("a"); val base = mod("base", "2.0-beta")
        val f = file(a)
        refuses { AdvancedUpdatePolicy.verify(listOf(a,base), f, listOf(a.manifest.copy(version = "2.0",
            dependencies = listOf(ModDependency("base", "2.0"))))) }
        refuses { AdvancedUpdatePolicy.verify(listOf(a), f, listOf(a.manifest.copy(version = "2.0",
            contentPackFor = ContentPackFor("not-installed")))) }
    }
    @Test fun staleSourcePinAndMovedFolderRefused() {
        val a = mod("a"); val f = file(a)
        AdvancedUpdatePolicy.validateSource(listOf(a), f, emptyMap())
        refuses { AdvancedUpdatePolicy.validateSource(listOf(a), f, mapOf("a" to "1.0")) }
        refuses { AdvancedUpdatePolicy.validateSource(listOf(a.copy(folderName = "other/a")), f, emptyMap()) }
        refuses { AdvancedUpdatePolicy.validateSource(listOf(mod("a", "1.1")), f, emptyMap()) }
        assertTrue(AdvancedUpdatePolicy.targetPresent(listOf(mod("a", "2.0")), f))
    }
}

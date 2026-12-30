package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class LocalSelectionIdentityTest {
    private val original = InstalledMod(ModManifest("Fixture", "Author", "1.0", "Test.Mod", ""),
        "Fixture", "/mods/Fixture", true, localInstanceId = "instance-a")
    private val id = "test.mod"

    @Test fun verifiedMovePreservesSelectionButReplacementDoesNot() {
        val moved = original.copy(folderName = "Category/Fixture", folderPath = "/mods/Category/Fixture")
        assertEquals(setOf(id), LocalSelectionIdentity.retain(setOf(id), listOf(original), listOf(moved)))
        assertTrue(LocalSelectionIdentity.retain(setOf(id), listOf(original), listOf(moved.copy(localInstanceId = "instance-b"))).isEmpty())
    }

    @Test fun duplicateAndMissingIdsAreRefused() {
        assertTrue(LocalSelectionIdentity.eligible(listOf(original, original.copy(folderPath = "/mods/Copy"))).isEmpty())
        assertTrue(LocalSelectionIdentity.retain(setOf(id), listOf(original), emptyList()).isEmpty())
        assertTrue(LocalSelectionIdentity.eligible(listOf(original.copy(manifest = original.manifest.copy(uniqueID = "")))).isEmpty())
    }

    @Test fun unindexedMoveIsConservativelyDroppedAndVisibleSelectionIsAdditive() {
        val fallback = original.copy(localInstanceId = null)
        assertTrue(LocalSelectionIdentity.retain(setOf(id), listOf(fallback), listOf(fallback.copy(folderPath = "/mods/Moved"))).isEmpty())
        assertEquals(setOf(id, "test.other"), LocalSelectionIdentity.merge(setOf(id), setOf("test.other")))
        val full = (1..ModSelectionPolicy.MAX_SELECTION).map { "test.$it" }.toSet()
        assertNull(LocalSelectionIdentity.merge(full, setOf("test.overflow")))
    }
}

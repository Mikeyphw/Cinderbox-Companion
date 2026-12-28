package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test

class ProfileWorkspacePolicyTest {
    private fun mod(id: String, enabled: Boolean, keys: List<String> = emptyList()) =
        InstalledMod(ModManifest("Example $id", "Test Author", "1.0", id, "", updateKeys = keys),
            "Group/$id", "/mods/Group/$id", enabled)

    @Test fun defaultIsProtectedAndStable() {
        val a = ProfileWorkspacePolicy.defaultProfile()
        assertEquals("Default", a.name)
        assertTrue(a.isProtected)
        assertEquals(a, ProfileWorkspacePolicy.defaultProfile())
    }

    @Test fun membershipOnlyChangesRequestedInstalledIds() {
        val a = mod("A", true)
        val b = mod("B", false)
        val c = mod("C", true)
        val profile = ProfileWorkspacePolicy.defaultProfile()
        assertEquals(setOf("a", "b", "c"), ProfileWorkspacePolicy.membership(profile, listOf(a,b,c), setOf("b"), true).enabledModIds)
        assertEquals(setOf("c"), ProfileWorkspacePolicy.membership(profile, listOf(a,b,c), setOf("a"), false).enabledModIds)
    }

    @Test fun searchFieldsAndNexusKeysAreValidated() {
        val a = mod("A", true, listOf("Nexus:123"))
        assertTrue(LocalModSearch.matches(a, "testauthor", setOf(LocalSearchField.AUTHOR), listOf(a)))
        assertTrue(LocalModSearch.matches(a, "Group", setOf(LocalSearchField.TOP_GROUP), listOf(a)))
        assertFalse(LocalModSearch.matches(a, "testauthor", setOf(LocalSearchField.NAME), listOf(a)))
        assertEquals("123", ProfileWorkspacePolicy.nexusId(a))
        assertNull(ProfileWorkspacePolicy.nexusId(a.copy(manifest = a.manifest.copy(updateKeys = listOf("Nexus:0", "Nexus:abc")))))
        assertNull(ProfileWorkspacePolicy.nexusId(a.copy(manifest = a.manifest.copy(updateKeys = listOf("Nexus:123", "Nexus:456")))))
    }
}

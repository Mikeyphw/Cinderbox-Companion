package com.sdvsync.fileaccess

import com.sdvsync.BuildConfig
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test

class PrivilegedLocalReadTest {
    @Test fun fixedRootsAndOnlyManifestReads() {
        assumeFalse(BuildConfig.CBNX_LAB)
        assertEquals("/storage/emulated/0/StardewValley/desktop/Mods",
            PrivilegedLocalRead.target("MODS", "").path)
        assertEquals("/storage/emulated/0/StardewValley/desktop/GameFiles",
            PrivilegedLocalRead.target("GAME_FILES", "").path)
        assertTrue(PrivilegedLocalRead.target("MODS", "Category/My Mod/manifest.json", true).path.endsWith("/My Mod/manifest.json"))
        val invalid = listOf(
            Triple("SAVES", "", false), Triple("MODS", "../Saves", false),
            Triple("MODS", "/etc", false), Triple("MODS", "x/../manifest.json", true),
            Triple("MODS", "x/config.json", true), Triple("GAME_FILES", "x/manifest.json", true),
            Triple("GAME_FILES", "Content", false), Triple("MODS", "manifest.json", true))
        invalid.forEach { (destination, path, manifest) ->
            assertTrue(runCatching { PrivilegedLocalRead.target(destination, path, manifest) }.isFailure)
        }
    }

    @Test fun linksNotPresentedAsReadableAndBoundsFailClosed() {
        val entries = PrivilegedLocalRead.decode(listOf("D|Good", "F|manifest.json", "X|Link"))!!
        assertTrue(entries[0].directory)
        assertFalse(entries[2].readable)
        assertNull(PrivilegedLocalRead.decode(List(4097) { "D|A" }))
        assertTrue(runCatching { PrivilegedLocalRead.decode(listOf("Z|Bogus")) }.isFailure)
    }
}

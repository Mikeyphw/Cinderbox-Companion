package com.sdvsync.mods.api

import org.junit.Assert.*
import org.junit.Test

class NexusWorkspaceDirectoryTest {
    @Test fun collectionQueryIsReadOnlyAndPinnedToStardew() {
        val query = createNexusCollectionOperation(20)
        assertTrue(query.document.contains("collectionsV2("))
        assertFalse(query.document.contains("downloadLink"))
        assertFalse(query.document.contains("modFiles"))
        assertEquals(20, query.variables["offset"])
        assertTrue(query.variables["filter"].toString().contains("stardewvalley"))
        assertTrue(query.variables["filter"].toString().contains("listed"))
        assertTrue(runCatching { createNexusCollectionOperation(-1) }.isFailure)
    }

    @Test fun collectionLinksAreCanonicalAndCannotInjectAnotherHost() {
        assertEquals("https://www.nexusmods.com/games/stardewvalley/collections/abc123",
            nexusCollectionUrl("abc123"))
        for (invalid in listOf("", "../other", "abc?x=1", "https://evil.invalid", "abc%2Fdef", "abc#frag"))
            assertNull(nexusCollectionUrl(invalid))
    }
}

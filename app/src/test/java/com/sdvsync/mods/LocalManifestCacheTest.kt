package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class LocalManifestCacheTest {
    @Test fun identicalContentsReuseParseAndEditsInvalidateEvenWithoutTimestamp() {
        val cache = LocalManifestCache()
        var calls = 0
        fun parse(text: String): ModManifest {
            calls++
            return ModManifest("Mod", "Author", text, "author.mod", "")
        }
        assertEquals("1", cache.parse("1", ::parse)?.version)
        assertEquals("1", cache.parse("1", ::parse)?.version)
        assertEquals("2", cache.parse("2", ::parse)?.version)
        assertEquals(2, calls)
    }

    @Test fun cachesInvalidResultsAndEvictsOldContent() {
        val cache = LocalManifestCache(1)
        var calls = 0
        val parse: (String) -> ModManifest? = { calls++; null }
        cache.parse("bad", parse)
        cache.parse("bad", parse)
        assertEquals(1, calls)
        cache.parse("other", parse)
        cache.parse("bad", parse)
        assertEquals(3, calls)
    }
}

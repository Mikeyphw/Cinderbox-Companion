package com.sdvsync.mods

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ModTreePathsTest {
    @Test fun recursiveInventoryAndHiddenState() {
        val root = Files.createTempDirectory("cbmod07-tree").toFile()
        try {
            for (path in listOf("Content/Packs/Alpha", "Frameworks/Alpha", ".Hidden/Beta")) {
                val folder = File(root, path).apply { mkdirs() }
                File(folder, "manifest.json").writeText("{}")
            }
            assertEquals(setOf("Content/Packs/Alpha", "Frameworks/Alpha", ".Hidden/Beta"),
                ModTreePaths.manifests(root).map { ModTreePaths.relative(root, it) }.toSet())
            assertEquals("Content/Packs/.Alpha", ModTreePaths.toggle("Content/Packs/Alpha", false))
            assertTrue(ModTreePaths.disabled(".Hidden/Beta"))
            assertTrue(runCatching { ModTreePaths.toggle(".Hidden/Beta", true) }.isFailure)
            assertEquals("Content/Packs", ModTreePaths.category(root, "Content/Packs"))
            assertTrue(runCatching { ModTreePaths.category(root, "Content/Packs/Alpha") }.isFailure)
            assertTrue(runCatching { ModTreePaths.resolve(root, "../outside") }.isFailure)
            assertTrue(runCatching { ModTreePaths.resolve(root, "content/Packs/Alpha") }.isFailure)
            assertFalse(ModTreePaths.disjoint(listOf("Content/Packs", "Content/Packs/Alpha")))
            assertFalse(ModTreePaths.disjoint(listOf("Content/Packs/Alpha", "content/packs/alpha")))
            Files.createSymbolicLink(File(root, "link").toPath(), File(root, "Content").toPath())
            assertTrue(runCatching { ModTreePaths.manifests(root) }.isFailure)
            assertTrue(runCatching { ModTreePaths.resolve(root, "link/Packs/Alpha") }.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun replacementChoicesOnlyApplyToKnownJobs() {
        val a = java.util.UUID.randomUUID().toString()
        val b = java.util.UUID.randomUUID().toString()
        val future = java.util.UUID.randomUUID().toString()
        try {
            ModReplacementChoices.select(a, setOf(b), ModReplacementMode.MERGE_FILES, true)
            assertEquals(ModReplacementMode.MERGE_FILES, ModReplacementChoices.mode(b))
            assertNull(ModReplacementChoices.mode(future))
            ModReplacementChoices.select(b, emptySet(), ModReplacementMode.CLEAN_REPLACE, false)
            assertEquals(ModReplacementMode.CLEAN_REPLACE, ModReplacementChoices.mode(b))
            assertNull(ModReplacementChoices.mode(a))
        } finally { listOf(a,b,future).forEach(ModReplacementChoices::forget) }
    }
}

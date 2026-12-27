package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ModConflictPolicyTest {
    private fun mod(id: String, enabled: Boolean = true, path: String = id) =
        ModHealthEntry(path, ModManifest(id, "Fixture", "1.0", id, ""), enabled)
    private fun patch(mod: ModHealthEntry, action: String, entries: Set<String>? = null,
                      conditional: Boolean = false) =
        AssetPatch(mod, "${mod.path}/content.json", 0, action, "data/items", entries, conditional)

    @Test fun sharedTargetsDistinguishCompetingLoadsOverlapAndDisjointData() {
        val a = mod("a"); val b = mod("b")
        assertEquals("COMPETING_LOAD", ModConflictPolicy.asset("data/items",
            listOf(patch(a, "load"), patch(b, "load", conditional = true)))?.kind)
        assertEquals("DATA_ENTRY_OVERLAP", ModConflictPolicy.asset("data/items",
            listOf(patch(a, "editdata", setOf("x")), patch(b, "editdata", setOf("x"))))?.kind)
        assertEquals("SHARED_DATA_TARGET", ModConflictPolicy.asset("data/items",
            listOf(patch(a, "editdata", setOf("x")), patch(b, "editdata", setOf("y"))))?.kind)
        assertEquals("SHARED_ASSET_TARGET", ModConflictPolicy.asset("data/items",
            listOf(patch(a, "editimage"), patch(b, "editimage")))?.kind)
        assertNull(ModConflictPolicy.asset("data/items", listOf(patch(a,"load"),patch(a,"editdata"))))
    }

    @Test fun loggerLabelsAreExactAndAmbiguityIsRetained() {
        val a = mod("Example.Mod", path = "a"); val b = mod("Example.Mod", path = "b")
        val log = ModHealth.analyzeLog(ByteArrayInputStream(("""
            [12:00:00 ERROR Example.Mod] Failed to load assembly.
            12:00:01	WARN	Example.Mod	Asset patch skipped.
            [12:00:02 WARN Example.Mod.Other] Asset conflict
            [12:00:03 WARN Other] unrelated warning
        """.trimIndent().replace("\\t", "\t")).toByteArray()))
        val signals = ModConflictPolicy.correlate(log, listOf(a,b))
        assertEquals(3, signals.size)
        assertEquals(listOf("a","b"), signals[0].owners.map { it.path })
        assertEquals(2, signals[1].owners.size)
        assertTrue(signals[2].owners.isEmpty())
    }

    @Test fun boundedJsonIgnoresCommentsAndQuotedBracesButRejectsExcessDepth() {
        assertTrue(ModConflictScanner.boundedJson("""{"foo":"[[{","bar":[1,2]}"""))
        assertTrue(ModConflictScanner.boundedJson("{ /* } ] */ \"hello\": [] }"))
        assertFalse(ModConflictScanner.boundedJson("[".repeat(33) + "]".repeat(33)))
        assertFalse(ModConflictScanner.boundedJson("{ /* never ends"))
    }

    @Test fun scannerHashesActualBytesAndDoesNotConfusePrivatePathsOrDisabledCopies() {
        val root = Files.createTempDirectory("mod13-scan").toFile()
        try {
            val a = mod("a"); val b = mod("b"); val disabled = mod("c", false, ".c")
            for (entry in listOf(a,b,disabled)) {
                val directory = File(root, entry.path).apply { mkdirs() }
                File(directory, "manifest.json").writeText(entry.manifest.uniqueID)
                File(directory, "common.dll").writeText(if (entry == b) "two" else "one")
                File(directory, "asset.png").writeText("same contents")
            }
            val report = ModHealthReport(root.absolutePath, listOf(a,b,disabled), emptyList(), 9, true, 0)
            val result = ModConflictScanner.scan(root, report)
            assertTrue(result.complete)
            assertEquals(9, result.files.size)
            assertEquals(setOf("DLL_NAME", "IDENTICAL_PAYLOAD"), result.findings.map { it.kind }.toSet())
            assertTrue(result.findings.all { item -> item.owners.map { it.path }.toSet() == setOf("a","b") })
            assertEquals("one", File(root, "a/common.dll").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun linkedAssetIsExcludedAndCoverageIsPartial() {
        val root = Files.createTempDirectory("mod13-link").toFile()
        val outside = Files.createTempFile("mod13-outside", ".dll")
        try {
            val a = mod("a")
            val directory = File(root, a.path).apply { mkdirs() }
            Files.createSymbolicLink(File(directory, "linked.dll").toPath(), outside)
            val result = ModConflictScanner.scan(root, ModHealthReport(root.absolutePath, listOf(a), emptyList(), 1, true, 0))
            assertFalse(result.complete)
            assertTrue(result.files.isEmpty())
            assertTrue(result.findings.isEmpty())
        } finally { root.deleteRecursively(); Files.deleteIfExists(outside) }
    }
}

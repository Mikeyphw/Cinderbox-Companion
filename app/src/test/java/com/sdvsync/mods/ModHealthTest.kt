package com.sdvsync.mods

import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import org.junit.Assert.*
import org.junit.Test

class ModHealthTest {
    private fun manifest(id: String, version: String = "1.0.0",
                         deps: List<ModDependency> = emptyList(),
                         api: String? = null, pack: ContentPackFor? = null) =
        ModManifest(id, "Fixture", version, id, "", minimumApiVersion = api,
            dependencies = deps, contentPackFor = pack)

    private fun mod(root: File, path: String, content: String) {
        File(root, path).mkdirs()
        File(root, "$path/manifest.json").writeText(content)
    }

    @Test fun reportsAllIndependentDefectsAndKeepsValidNestedInventory() {
        val root = Files.createTempDirectory("mod08").toFile()
        try {
            mod(root, "Frameworks/One", "one")
            mod(root, "Packs/Duplicate", "dup")
            mod(root, ".Disabled/Provider", "disabled")
            mod(root, "Packs/Consumer", "consumer")
            mod(root, "Broken/Invalid", "invalid")
            mod(root, "Packs/Consumer/assets/nested", "hidden")
            File(root, "Unpacked/Orphan").mkdirs()
            File(root, "Unpacked/Orphan/content.json").writeText("{}")
            File(root, "Empty category").mkdirs()
            File(root, "Packs/Consumer/assets/empty").mkdirs()
            File(root, "Packs/Consumer/assets/ordinary.txt").writeText("asset")
            File(root, ".m9-batch-fixture").mkdirs()
            mod(root, ".m9-batch-fixture/HiddenWork", "dup")
            val manifests = mapOf("one" to manifest("Provider.One"),
                "dup" to manifest("provider.one"), "disabled" to manifest("Provider.Disabled"),
                "hidden" to manifest("Invalid.Nested"),
                "consumer" to manifest("Consumer", deps = listOf(
                    ModDependency("Provider.One"), ModDependency("Provider.Disabled"),
                    ModDependency("Missing.Required"), ModDependency("Missing.Optional", isRequired = false)),
                    api = "4.5.0"))
            val before = snapshot(root)
            val report = ModHealth.scan(root) { manifests[it] }
            assertFalse(report.complete)
            assertEquals(4, report.entries.size)
            val duplicate = report.issues.single { it.code == "DUPLICATE_ID" }
            assertEquals(setOf("Frameworks/One", "Packs/Duplicate"), duplicate.relatedPaths.toSet())
            assertTrue(report.issues.any { it.code == "INVALID_MANIFEST" && it.path == "Broken/Invalid/manifest.json" })
            assertTrue(report.issues.any { it.code == "MANIFEST_LAYOUT" && it.path.endsWith("nested/manifest.json") })
            assertTrue(report.issues.any { it.code == "NO_MANIFEST" && it.path == "Unpacked/Orphan" })
            assertTrue(report.issues.any { it.code == "EMPTY_FOLDER" && it.path == "Empty category" && it.severity == ModHealthSeverity.INFO })
            assertFalse(report.issues.any { it.path == "Packs/Consumer/assets/empty" })
            assertTrue(report.issues.any { it.code == "AMBIGUOUS_DEPENDENCY" })
            assertTrue(report.issues.any { it.code == "DISABLED_DEPENDENCY" && it.relatedPaths == listOf(".Disabled/Provider") })
            assertEquals(ModHealthSeverity.WARNING, report.issues.single { it.message.startsWith("Required dependency Missing.Required") }.severity)
            assertEquals(ModHealthSeverity.INFO, report.issues.single { it.message.startsWith("Optional dependency Missing.Optional") }.severity)
            assertEquals(before, snapshot(root))
        } finally { root.deleteRecursively() }
    }

    @Test fun distinguishesMinimumVersionAndContentPackProvider() {
        val root = Files.createTempDirectory("mod08-versions").toFile()
        try {
            mod(root, "Category/Provider", "provider")
            mod(root, "Other/Content Pack", "pack")
            val report = ModHealth.scan(root) {
                when (it) {
                    "provider" -> manifest("Framework", "1.2.0")
                    "pack" -> manifest("Pack", api = "4.5.0", deps = listOf(ModDependency("SMAPI", "99.0")), pack = ContentPackFor("FRAMEWORK", "2.0.0"))
                    else -> null
                }
            }
            assertTrue(report.complete)
            assertEquals("Other/Content Pack", report.issues.single { it.code == "DEPENDENCY_VERSION" }.path)
            assertTrue(report.issues.none { it.code == "MISSING_DEPENDENCY" })
            val old = ModHealth.analyzeLog(ByteArrayInputStream("[SMAPI] SMAPI 4.4.0 with Stardew Valley 1.6.15".toByteArray()))
            assertEquals("4.4.0", old.apiVersion)
            assertTrue(ModHealth.apiIssues(report, old).isEmpty())
            val new = ModHealth.analyzeLog(ByteArrayInputStream("SMAPI 4.5.2 with Stardew Valley 1.6.15".toByteArray()))
            assertTrue(ModHealth.apiIssues(report, new).isEmpty())
            assertTrue(ModHealth.apiIssues(report, null).isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun linksAndCaseCollisionsDoNotFollowTargetsAndMissingRootIsNotHealthy() {
        val root = Files.createTempDirectory("mod08-links").toFile()
        val outside = Files.createTempDirectory("mod08-outside").toFile()
        val link = File(root, "OutsideLink").toPath()
        try {
            mod(outside, "Secret", "outside")
            Files.createSymbolicLink(link, outside.toPath())
            mod(root, "Category/Alpha", "inside")
            mod(root, "Category/alpha", "inside")
            val report = ModHealth.scan(root) { value ->
                assertNotEquals("outside", value)
                manifest("Inside")
            }
            assertFalse(report.complete)
            assertTrue(report.issues.any { it.code == "LINK" && it.path == "OutsideLink" })
            assertTrue(report.issues.any { it.code == "CASE_COLLISION" && it.relatedPaths.size == 2 })
            assertEquals(2, report.entries.size)
            assertFalse(ModHealth.scan(File(root, "missing")) { null }.complete)
            assertFalse(ModHealth.scan(link.toFile()) { error("linked root read") }.complete)
            assertEquals("outside", File(outside, "Secret/manifest.json").readText())
        } finally {
            Files.deleteIfExists(link)
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test fun oversizedAndMisnamedManifestsAreReportedWithoutParsing() {
        val root = Files.createTempDirectory("mod08-bounds").toFile()
        try {
            File(root, "Big").mkdirs()
            File(root, "Big/manifest.json").writeBytes(ByteArray(262145) { 65 })
            File(root, "Wrong").mkdirs()
            File(root, "Wrong/Manifest.json").writeText("{}")
            val result = ModHealth.scan(root) { error("unsafe manifest parsed") }
            assertFalse(result.complete)
            assertTrue(result.issues.any { it.code == "INVALID_MANIFEST" && it.path == "Big/manifest.json" })
            assertTrue(result.issues.any { it.code == "MANIFEST_LAYOUT" && it.path == "Wrong/Manifest.json" })
        } finally { root.deleteRecursively() }
    }

    @Test fun logAnalysisRecognizesRealFormatsAndBoundsUntrustedInput() {
        val source = """[SMAPI] SMAPI 4.5.2 with Stardew Valley 1.6.15
18:12:22 ERROR SMAPI Failed: duplicate installed mod.
[18:12:23 WARN Content Patcher] Missing dependency.
[ERROR SMAPI] Failed to load mod.
A normal line mentioning ERROR is not a log severity.
"""
        val report = ModHealth.analyzeLog(source.byteInputStream())
        assertEquals("4.5.2", report.apiVersion)
        assertEquals("1.6.15", report.gameVersion)
        assertEquals(2, report.errorCount)
        assertEquals(1, report.warningCount)
        assertEquals(listOf(2, 3, 4), report.findings.map { it.line })
        val multiple = ModHealth.analyzeLog((source + "SMAPI 4.4.0 with Stardew Valley 1.6.10").byteInputStream())
        assertTrue(multiple.conflictingVersions)
        assertNull(multiple.apiVersion)
        val overflow = ModHealth.analyzeLog(("ERROR test\n".repeat(501)).byteInputStream())
        assertTrue(overflow.truncated)
        assertEquals(501, overflow.errorCount)
        assertEquals(500, overflow.findings.size)
        assertTrue(runCatching { ModHealth.analyzeLog(ByteArray(4 * 1024 * 1024 + 1).inputStream()) }.isFailure)
        assertTrue(runCatching { ModHealth.analyzeLog(byteArrayOf(0, 1, 2).inputStream()) }.isFailure)
    }

    private fun snapshot(root: File): Map<String, String> {
        val result = mutableMapOf<String, String>()
        Files.walk(root.toPath()).use { paths -> paths.forEach { path ->
            result[root.toPath().relativize(path).toString()] =
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) path.toFile().readText()
                else "DIR"
        } }
        return result
    }
}

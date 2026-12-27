package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.ModManifest
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModConflictScannerDeviceTest {
    @Test fun staticContentPatcherIncludesAndDataOverlapAreReadOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "mod13-cp").toFile()
        try {
            fun pack(id: String): ModHealthEntry {
                File(root,id).mkdirs()
                File(root,"$id/manifest.json").writeText(id)
                return ModHealthEntry(id, ModManifest(id, "Fixture", "1.0", id, "",
                    contentPackFor = ContentPackFor("Pathoschild.ContentPatcher")), true)
            }
            val a = pack("a"); val b = pack("b")
            File(root,"a/content.json").writeText("""{"Changes":[{"Action":"Include","FromFile":"extra.json","When":{"Season":"spring"}},
                {"Action":"Load","Target":"Maps/Town","FromFile":"town.tmx"}]}""")
            File(root,"a/extra.json").writeText("""{"Changes":[{"Action":"EditData","Target":"Data/Items","Entries":{"entry":{"Name":"A"}}}]}""")
            File(root,"b/content.json").writeText("""{"Changes":[{"Action":"EditData","Target":"data/items","Fields":{"Entry":{"Name":"B"}}},
                {"Action":"Load","Target":"Maps/Town","FromFile":"town.tmx"},
                {"Action":"Include","FromFile":"../outside.json"},
                {"Action":"EditData","Target":"Data/{{Dynamic}}","Entries":{"a":"b"}}]}""")
            val before = root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readText() }
            val report = ModConflictScanner.scan(root, ModHealthReport(root.absolutePath, listOf(a,b), emptyList(), 5, true, 0))
            assertFalse(report.complete)
            assertTrue(report.unresolved >= 2)
            val overlap = report.findings.single { it.kind == "DATA_ENTRY_OVERLAP" }
            assertTrue(overlap.paths.any { it.startsWith("a/extra.json") })
            assertTrue(overlap.explanation.contains("conditions", ignoreCase = true))
            assertTrue(report.findings.any { it.kind == "COMPETING_LOAD" && it.subject == "maps/town" })
            assertEquals(before, root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readText() })
        } finally { root.deleteRecursively() }
    }

    @Test fun includeCycleAndMissingFileCannotProduceCleanScan() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "mod13-cycle").toFile()
        try {
            val dir = File(root,"cycle").apply { mkdir() }
            File(dir,"content.json").writeText("""{"Changes":[{"Action":"Include","FromFile":"content.json"},
                {"Action":"Include","FromFile":"missing.json"}]}""")
            val mod = ModHealthEntry("cycle", ModManifest("cycle", "Fixture", "1.0", "cycle", "",
                contentPackFor = ContentPackFor("Pathoschild.ContentPatcher")), true)
            val result = ModConflictScanner.scan(root, ModHealthReport(root.absolutePath, listOf(mod), emptyList(), 1, true, 0))
            assertFalse(result.complete)
            assertTrue(result.unresolved >= 2)
        } finally { root.deleteRecursively() }
    }
}

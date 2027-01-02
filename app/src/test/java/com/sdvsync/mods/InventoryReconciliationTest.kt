package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class InventoryReconciliationTest {
    private fun parse(text: String): ModManifest? {
        val parts = text.split(':')
        if (parts.size != 2) return null
        return ModManifest(parts[0], "Fixture", parts[1], parts[0], "")
    }

    @Test fun independentCoverageAndRotatingAudit() {
        assertFalse(InventoryReconcilePolicy.coverageDue(20_000, 1_000))
        assertTrue(InventoryReconcilePolicy.coverageDue(31_000, 1_000))
        val paths = (0..39).map { "Mod%02d".format(it) }
        val first = InventoryReconcilePolicy.audit(paths, null)
        val second = InventoryReconcilePolicy.audit(paths, first.next)
        val third = InventoryReconcilePolicy.audit(paths, second.next)
        assertEquals(16, first.paths.size)
        assertTrue(first.paths.intersect(second.paths).isEmpty())
        assertEquals(paths.toSet(), first.paths + second.paths + third.paths)
    }

    @Test fun externalFolderRenameAddRemoveAndManifestChange() {
        val root = Files.createTempDirectory("cb-mod24-inventory").toFile()
        try {
            val binding = InventoryBinding("fixture", root.absolutePath, "root", "DIRECT", "")
            fun write(path: String, body: String): File {
                val dir = File(root, path).apply { mkdirs() }
                File(dir, "manifest.json").writeText(body)
                return dir
            }
            val a = write("Content/Packs/A", "a:1")
            val b = write("Content/B", "b:1")
            val stable = write("Frameworks/C", "c:1")
            val before = DirectInventoryObservation.observe(root, null, true, parse = ::parse)
            val first = InventoryIndexPolicy.reconcile(null, binding, before.records, categories = before.categories)
            val id = first.mods.single { it.folderName == "Content/Packs/A" }.localInstanceId
            assertTrue(a.renameTo(File(a.parentFile, ".A")))
            assertTrue(b.deleteRecursively())
            write("Content/D", "d:1")
            val manifest = File(stable, "manifest.json")
            val stamp = manifest.lastModified()
            manifest.writeText("c:2")
            assertTrue(manifest.setLastModified(stamp))
            val scoped = DirectInventoryObservation.observe(root, first, false,
                setOf("Content/Packs/A", "Content/Packs/.A", "Content/B", "Content/D"), parse = ::parse)
            assertTrue(scoped.scoped)
            val second = InventoryIndexPolicy.reconcile(first, binding, scoped.records, categories = scoped.categories)
            assertEquals(setOf("Content/Packs/.A", "Content/D", "Frameworks/C"), second.mods.map { it.folderName }.toSet())
            val moved = second.mods.single { it.folderName == "Content/Packs/.A" }
            assertFalse(moved.enabled)
            assertEquals(id, moved.localInstanceId)
            // Deliberately omit watcher events for C. A bounded audit must catch
            // even a same-size edit with restored mtime.
            val full = DirectInventoryObservation.observe(root, second, false,
                setOf("Content/D"), setOf("Frameworks/C"), false, ::parse)
            assertFalse(full.scoped)
            assertEquals("2", full.records.single { it.mod.folderName == "Frameworks/C" }.mod.manifest.version)
            assertTrue(full.manifestsRead < full.records.size)
            val third = InventoryIndexPolicy.reconcile(second, binding, full.records, categories = full.categories)
            File(root, "Content/D/manifest.json").writeText("")
            val invalid = DirectInventoryObservation.observe(root, third, false,
                setOf("Content/D/manifest.json"), parse = ::parse)
            assertFalse(invalid.records.any { it.mod.folderName == "Content/D" })
        } finally { root.deleteRecursively() }
    }

    @Test fun wholeNestedCategoryMoveAndSuffixDisabled() {
        val root = Files.createTempDirectory("cb-mod24-nested").toFile()
        try {
            val folder = File(root, "Group/Nested/Mod").apply { mkdirs() }
            File(folder, "manifest.json").writeText("nested:1")
            val legacy = File(root, "Legacy.disabled").apply { mkdirs() }
            File(legacy, "manifest.json").writeText("legacy:1")
            val binding = InventoryBinding("fixture", root.absolutePath, "r", "DIRECT", "")
            val initial = DirectInventoryObservation.observe(root, null, true, parse = ::parse)
            val old = InventoryIndexPolicy.reconcile(null, binding, initial.records, categories = initial.categories)
            assertTrue(File(root, "Group").renameTo(File(root, ".Group")))
            val observation = DirectInventoryObservation.observe(root, old, false,
                setOf("Group", ".Group"), parse = ::parse)
            assertEquals(setOf(".Group/Nested/Mod", "Legacy.disabled"), observation.records.map { it.mod.folderName }.toSet())
            assertTrue(observation.records.none { it.mod.enabled })
            assertFalse("Group" in observation.categories)
            assertTrue(".Group/Nested" in observation.categories)
        } finally { root.deleteRecursively() }
    }
}

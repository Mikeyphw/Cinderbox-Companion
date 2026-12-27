package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.models.InstallResult
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Usf05MixedReplacementTest {
    @Test
    fun mixedModesPreserveNestedDestinationsAndBindApproval() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "usf05-").toFile()
        try {
            val mods = root.resolve("Mods").apply { mkdirs() }
            val manager = ModFileManager(context, ModManifestParser(), mods)
            fun manifest(id: String, version: String) =
                """{"Name":"$id","Author":"Test","Version":"$version","Description":"Fixture","UniqueID":"$id","ContentPackFor":{"UniqueID":"Pathoschild.ContentPatcher"}}"""
            for ((folder, id) in listOf("Visuals/OldA" to "Test.A", "Gameplay/OldB" to "Test.B")) {
                val directory = mods.resolve(folder).apply { mkdirs() }
                directory.resolve("manifest.json").writeText(manifest(id, "1.0.0"))
                directory.resolve("orphan.txt").writeText("old")
                directory.resolve("config.json").writeText("""{"keep":true}""")
            }
            mods.resolve("New/Category").mkdirs()
            val archive = root.resolve("mixed.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                for ((folder, id) in listOf("IncomingA" to "Test.A", "IncomingB" to "Test.B", "IncomingC" to "Test.C")) {
                    for ((name, value) in mapOf("manifest.json" to manifest(id, "2.0.0"), "content.json" to "{}", "config.json" to "{}")) {
                        zip.putNextEntry(ZipEntry("$folder/$name"))
                        zip.write(value.toByteArray())
                        zip.closeEntry()
                    }
                }
            }
            val clean = ModReplacementMode.CLEAN_REPLACE
            val merge = ModReplacementMode.MERGE_FILES
            val choices = mapOf("test.a" to merge, "test.b" to clean)
            val preview = manager.previewFromZip(archive, clean, "New/Category", choices)
            assertTrue(preview.replacementChoicesComplete(null))
            assertEquals(mapOf("Test.A" to "MERGE", "Test.B" to "REPLACE", "Test.C" to "ADD"),
                preview.changes.associate { it.uniqueId to it.action })
            val incomplete = manager.previewFromZip(archive, clean, "New/Category", mapOf("test.a" to merge))
            assertFalse(incomplete.replacementChoicesComplete(null))
            assertNotEquals(preview.approvalKey, incomplete.approvalKey)
            assertTrue(manager.installFromZip(archive, preview.approvalKey, clean, "New/Category",
                mapOf("test.a" to clean)) is InstallResult.Error)
            assertTrue(mods.resolve("Gameplay/OldB/orphan.txt").exists())
            assertTrue(runCatching {
                manager.previewFromZip(archive, clean, "New/Category", mapOf("test.c" to clean))
            }.isFailure)
            assertTrue(manager.installFromZip(archive, preview.approvalKey, clean, "New/Category", choices) is InstallResult.Success)
            assertTrue(mods.resolve("Visuals/OldA/orphan.txt").exists())
            assertFalse(mods.resolve("Gameplay/OldB/orphan.txt").exists())
            for (folder in listOf("Visuals/OldA", "Gameplay/OldB")) {
                assertEquals("""{"keep":true}""", mods.resolve("$folder/config.json").readText())
                assertTrue(mods.resolve("$folder/content.json").isFile)
            }
            assertTrue(mods.resolve("New/Category/IncomingC/manifest.json").isFile)
            assertFalse(mods.resolve("New/Category/IncomingA").exists())
            assertFalse(mods.resolve("New/Category/IncomingB").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

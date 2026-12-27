package com.sdvsync.mods

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Catalog installed badges never migrate legacy paths or recover local transactions. */
@RunWith(AndroidJUnit4::class)
class ModCatalogIsolationDeviceTest {
    @Test fun catalogObservationPreservesLegacyFolderAndBytes() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "mod11-catalog-").toFile()
        try {
            val context = object : ContextWrapper(base) {
                override fun getFilesDir(): File = File(root, "private").apply { mkdirs() }
            }
            val mods = File(root, "Mods").apply { mkdir() }
            val legacy = File(mods, "Alpha.disabled").apply { mkdir() }
            val manifest = File(legacy, "manifest.json")
            val content = """{"Name":"Alpha","Author":"Fixture","Version":"1.0.0","UniqueID":"Fixture.Alpha"}"""
            manifest.writeText(content)
            val manager = ModFileManager(context, ModManifestParser(), mods)
            val observed = manager.observeInstalledModsForCatalog().single()
            assertEquals("Alpha.disabled", observed.folderName)
            assertFalse(observed.enabled)
            assertEquals(content, manifest.readText())
            assertFalse(File(mods, ".Alpha").exists())
            assertEquals(".Alpha", manager.listInstalledMods().single().folderName)
            assertFalse(legacy.exists())
        } finally { root.deleteRecursively() }
    }
}

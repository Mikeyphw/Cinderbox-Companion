package com.sdvsync.mods

import android.content.ContextWrapper
import com.sdvsync.installation.ExternalGameInstallationAdapter
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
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
    @Test fun inspectionAdapterCannotEnterWritableModService() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "work03-inspection-").toFile()
        try {
            val adapter = ExternalGameInstallationAdapter(root)
            assertTrue(adapter.supports(InstallationCapability.INSPECT_GAME))
            assertFalse(adapter.supports(InstallationCapability.MANAGE_MODS))
            assertNull(adapter.location(InstallationLocation.MODS))
            assertTrue(runCatching { ModFileManager(base, ModManifestParser(), adapter) }.isFailure)
            val admission = ModDownloadManager(base, adapter).startDownload(
                "https://example.invalid/fixture.zip", "Fixture", "1", "nexus", "2")
            assertFalse(admission.accepted)
            assertEquals("STORAGE_UNAVAILABLE", admission.reason)
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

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

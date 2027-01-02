package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.models.InstallResult
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModFileManagerTest {
    private lateinit var root: File
    private lateinit var manager: ModFileManager

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = Files.createTempDirectory(context.cacheDir.toPath(), "mod-test-").toFile()
        manager = ModFileManager(context, ModManifestParser(), root.resolve("Mods"))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun installDisableUpdateEnableAndRemove() {
        assertTrue(reviewedInstall(archive("1.0.0")) is InstallResult.Success)
        assertTrue(manager.disableMod("TestMod"))
        val disabled = manager.listInstalledMods().single()
        assertFalse(disabled.enabled)
        assertEquals(".TestMod", disabled.folderName)
        File(disabled.folderPath, "config.json").writeText("{\"option\":true}")
        assertTrue(reviewedInstall(archive("2.0.0")) is InstallResult.Success)
        val updated = manager.listInstalledMods().single()
        assertFalse(updated.enabled)
        assertEquals("2.0.0", updated.manifest.version)
        assertEquals("{\"option\":true}", File(updated.folderPath, "config.json").readText())
        assertTrue(manager.enableMod(updated.folderName))
        assertTrue(manager.listInstalledMods().single().enabled)
        assertTrue(manager.removeMod("TestMod"))
        assertTrue(manager.listInstalledMods().isEmpty())
    }

    @Test
    fun legacyDisabledFoldersAreConvertedToSmapiIgnoredNames() {
        assertTrue(reviewedInstall(archive("1.0.0")) is InstallResult.Success)
        val old = root.resolve("Mods/TestMod.disabled")
        assertTrue(root.resolve("Mods/TestMod").renameTo(old))
        val mod = manager.listInstalledMods().single()
        assertEquals(".TestMod", mod.folderName)
        assertFalse(mod.enabled)
        assertFalse(old.exists())
    }

    @Test
    fun exactUpdateOfNestedLegacyDisabledFolderRecordsOnlyCommittedFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = "cbmod26-fixture-" + java.util.UUID.randomUUID()
        val store = AdvancedUpdateStore(context, prefs)
        try {
            assertTrue(reviewedInstall(archive("1.0.0")) is InstallResult.Success)
            val relative = "Nested/Sub/TestMod.disabled"
            val target = root.resolve("Mods/$relative")
            target.parentFile!!.mkdirs()
            assertTrue(root.resolve("Mods/TestMod").renameTo(target))
            File(target, "config.json").writeText("""{"keep":true}""")
            File(target, "old.txt").writeText("old")
            val (before, binding) = manager.observeUpdateInventorySnapshot()
            val local = before.single()
            assertFalse(local.enabled)
            val selection = UpdateFileSelection("test.fixture", "1.0.0", "2.0.0", relative,
                "999999999991", "999999999992", "Fixture archive")
            store.save(before, listOf(selection), binding)
            // A matching manifest alone (e.g. an external update) is not the selected file.
            val external = before.map { it.copy(manifest = it.manifest.copy(version = "2.0.0")) }
            assertFalse(store.completed(external, selection, binding))
            val zip = archive("2.0.0")
            val reviewed = manager.previewFromZip(zip)
            assertEquals(relative, reviewed.changes.single().folder)
            assertTrue(runCatching { store.verify(before, "nexus", selection.modId, selection.fileId,
                reviewed.copy(storageBinding = "0".repeat(64))) }.isFailure)
            val result = store.withVerified(before, "nexus", selection.modId, selection.fileId, reviewed) {
                manager.installFromZip(zip, reviewed.approvalKey)
            }
            assertTrue(result is InstallResult.Success)
            val (after, freshBinding) = manager.observeUpdateInventorySnapshot()
            assertEquals(binding, freshBinding)
            assertEquals(relative, after.single().folderName)
            assertFalse(after.single().enabled)
            assertEquals("""{"keep":true}""", File(target, "config.json").readText())
            assertFalse(File(target, "old.txt").exists())
            // Reopened store observes the durable receipt; wrong root never qualifies.
            val reopened = AdvancedUpdateStore(context, prefs)
            assertTrue(reopened.completed(after, selection, binding))
            assertFalse(reopened.completed(after, selection, "0".repeat(64)))
            assertFalse(reopened.completed(before, selection, binding))
        } finally {
            context.getSharedPreferences(prefs, 0).edit().clear().commit()
        }
    }

    @Test
    fun archiveTraversalIsRejected() {
        val archive = root.resolve("unsafe.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../escape"))
            zip.write("bad".toByteArray())
            zip.closeEntry()
        }
        assertTrue(runCatching { reviewedInstall(archive) }.isFailure)
        assertFalse(root.resolve("escape").exists())
    }

    @Test
    fun disablingNeverOverwritesAnotherFolder() {
        assertTrue(reviewedInstall(archive("1.0.0")) is InstallResult.Success)
        root.resolve("Mods/.TestMod").mkdirs()
        root.resolve("Mods/.TestMod/keep").writeText("keep")
        assertFalse(manager.disableMod("TestMod"))
        assertEquals("keep", root.resolve("Mods/.TestMod/keep").readText())
        assertTrue(root.resolve("Mods/TestMod/manifest.json").isFile)
    }

    @Test
    fun unrelatedBrokenInventoryDoesNotBlockReviewedInstallation() {
        val broken = root.resolve("Mods/Nested/Broken").apply { mkdirs() }
        val manifest = File(broken, "manifest.json").apply { writeText("not JSON") }
        val ordinary = root.resolve("Mods/Category/Healthy").apply { mkdirs() }
        File(ordinary, "manifest.json").writeText("""{"Name":"Healthy","Version":"1.0","UniqueID":"Fixture.Healthy"}""")
        val zip = archive("1.0.0")
        val result = manager.scanHealth()
        assertFalse(result.complete)
        assertTrue(result.entries.any { it.path == "Category/Healthy" })
        assertTrue(result.issues.any { it.code == "INVALID_MANIFEST" && it.path == "Nested/Broken/manifest.json" })
        val preview = manager.previewFromZip(zip)
        assertEquals("ADD", preview.changes.single().action)
        assertTrue(preview.inventoryWarning.orEmpty().contains("Nested/Broken/manifest.json"))
        assertFalse(root.resolve("Mods/TestMod").exists())
        assertTrue(manager.installFromZip(zip, preview.approvalKey) is InstallResult.Success)
        assertEquals("not JSON", manifest.readText())
        assertTrue(File(ordinary, "manifest.json").isFile)
        assertTrue(root.resolve("Mods/TestMod/manifest.json").isFile)
        assertTrue(runCatching { manager.listInstalledMods() }.isFailure)
    }

    @Test
    fun invalidMatchingIdentityAndOccupiedUnknownFolderCannotBeOverwritten() {
        val broken = root.resolve("Mods/Other").apply { mkdirs() }
        val manifest = File(broken, "manifest.json").apply { writeText("""{"UniqueID":"Test.Fixture"}""") }
        val zip = archive("1.0.0")
        assertTrue(runCatching { manager.previewFromZip(zip) }.exceptionOrNull()?.message.orEmpty()
            .contains("Incoming mod identity conflicts"))
        manifest.writeText("not JSON")
        val occupied = root.resolve("Mods/TestMod").apply { mkdirs() }
        File(occupied, "keep").writeText("preserve")
        assertTrue(runCatching { manager.previewFromZip(zip) }.isFailure)
        assertEquals("preserve", File(occupied, "keep").readText())
    }

    @Test
    fun nestedManifestCannotBeDeletedByReplacement() {
        val parent = root.resolve("Mods/TestMod").apply { mkdirs() }
        File(parent, "manifest.json").writeText("""{"Name":"Test Mod","Version":"1","UniqueID":"Test.Fixture"}""")
        val child = File(parent, "Nested").apply { mkdirs() }
        val nested = File(child, "manifest.json").apply {
            writeText("""{"Name":"Nested","Version":"1","UniqueID":"Other.Mod"}""")
        }
        val zip = archive("2.0.0")
        assertTrue(runCatching { manager.previewFromZip(zip) }.exceptionOrNull()?.message.orEmpty()
            .contains("contains an invalid or nested manifest"))
        assertTrue(nested.isFile)
    }

    @Test
    fun unrelatedLargeAssetTreeIsNotTraversedDuringReviewOrCommit() {
        val unrelated = root.resolve("Mods/Content/BigMod").apply { mkdirs() }
        File(unrelated, "manifest.json").writeText("""{"Name":"Big","Version":"1","UniqueID":"Other.Big"}""")
        var deep = unrelated
        repeat(55) { deep = File(deep, "asset").apply { mkdir() } }
        val sentinel = File(deep, "keep").apply { writeText("unchanged") }
        val zip = archive("1.0.0")
        val preview = manager.previewFromZip(zip)
        assertEquals("ADD", preview.changes.single().action)
        assertTrue(manager.installFromZip(zip, preview.approvalKey) is InstallResult.Success)
        assertEquals("unchanged", sentinel.readText())
        assertTrue(runCatching { manager.listInstalledMods() }.isFailure)
    }

    @Test
    fun reviewHashIncludesCentralDirectoryAndZipComment() {
        val zip = root.resolve("commented.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.setComment("x".repeat(32_000))
            out.putNextEntry(ZipEntry("TestMod/manifest.json"))
            out.write("""{"Name":"Test","Version":"1","UniqueID":"Test.Fixture"}""".toByteArray())
            out.closeEntry()
        }
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
        val review = manager.previewFromZip(zip)
        assertEquals(expected, review.sha256)
        // Changing only the raw ZIP comment must invalidate the approval too.
        java.io.RandomAccessFile(zip, "rw").use {
            it.seek(it.length() - 1)
            it.writeByte('y'.code)
        }
        assertTrue(manager.installFromZip(zip, review.approvalKey) is InstallResult.Error)
        val fresh = manager.previewFromZip(zip)
        assertTrue(manager.installFromZip(zip, fresh.approvalKey) is InstallResult.Success)
    }

    @Test
    fun changedInventoryWarningInvalidatesCleanApproval() {
        val zip = archive("1.0.0")
        val clean = manager.previewFromZip(zip)
        assertNull(clean.inventoryWarning)
        val broken = root.resolve("Mods/Broken").apply { mkdirs() }
        File(broken, "manifest.json").writeText("not JSON")
        assertTrue(manager.installFromZip(zip, clean.approvalKey) is InstallResult.Error)
        assertFalse(root.resolve("Mods/TestMod").exists())
    }

    @Test
    fun exactDependencyBindingsPersistAndRefuseWrongArchiveIdentity() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "9000000" + (System.nanoTime().let { if (it == Long.MIN_VALUE) 0 else kotlin.math.abs(it) } % 10000)
        val ctx = object : android.content.ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                base.getSharedPreferences("mod09-test-$id-$name", mode)
            override fun getFilesDir(): File = root.resolve("dependency-private").apply { mkdirs() }
        }
        val queue = DependencyQueue(ctx)
        val binding = DependencyFile("test.fixture", listOf("2.0"), id, "123", "Test fixture")
        try {
            queue.save(listOf(binding))
            assertEquals(listOf(binding), DependencyQueue(ctx).active())
            assertTrue(queue.requiresReview("nexus", id, "123"))
            assertFalse(queue.requiresReview("nexus", id, "124"))
            assertFalse(queue.requiresReview("local", id, "123"))
            assertFalse(binding.matches(manager.previewFromZip(archive("1.0.0")).manifests))
            assertTrue(binding.matches(manager.previewFromZip(archive("2.0.0")).manifests))
            assertTrue(runCatching { queue.save(listOf(binding.copy(uniqueId = "other.id"))) }.isFailure)
            queue.clear()
            assertTrue(DependencyQueue(ctx).active().isEmpty())
            assertTrue(queue.requiresReview("nexus", id, "123"))
            val row = ModDownloadJournal(ctx).admit("Other", "nexus", id, "124")
            assertTrue(row.accepted)
            assertTrue(runCatching { queue.save(listOf(binding.copy(fileId = "124"))) }.isFailure)
        } finally {
            ctx.getSharedPreferences("dependency-queue-v1", 0).edit().clear().commit()
            ctx.getSharedPreferences("cinderbox_mod_download_journal_v1", 0).edit().clear().commit()
        }
    }

    /** Installation requires explicit approval of the current ZIP bytes and targets. */
    private fun reviewedInstall(file: File): InstallResult {
        val reviewed = manager.previewFromZip(file)
        return manager.installFromZip(file, reviewed.approvalKey)
    }

    private fun archive(version: String): File {
        val archive = root.resolve("mod.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("TestMod/manifest.json"))
            zip.write(
                """{
                    "Name":"Test Mod", "Author":"Test", "Version":"$version",
                    "Description":"Test fixture", "UniqueID":"Test.Fixture",
                    "ContentPackFor":{"UniqueID":"Pathoschild.ContentPatcher"}
                }""".toByteArray()
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("TestMod/content.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        return archive
    }
}

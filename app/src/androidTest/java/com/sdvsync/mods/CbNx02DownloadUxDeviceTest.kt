package com.sdvsync.mods

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.sdvsync.mods.api.SmapiUpdateChecker
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import com.sdvsync.ui.viewmodels.ModManagerState
import okhttp3.OkHttpClient
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Isolated app-private fixtures only; never touches the real Mods directory or Nexus. */
@RunWith(AndroidJUnit4::class)
class CbNx02DownloadUxDeviceTest {
    @Test fun approvalCanBeDisabledAndRestored() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = ModDownloadPreferences.requiresApproval(context)
        try {
            ModDownloadPreferences.setRequiresApproval(context, false)
            assertFalse(ModDownloadPreferences.requiresApproval(context))
            ModDownloadPreferences.setRequiresApproval(context, true)
            assertTrue(ModDownloadPreferences.requiresApproval(context))
        } finally {
            ModDownloadPreferences.setRequiresApproval(context, previous)
        }
    }

    @Test fun queuedReviewPreservesExactFileIdsAndPromotesNext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "cbnx02-queue-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            val zip = File(dir, "fixture.zip")
            zip.writeText("synthetic fixture, not an installable ZIP")
            val queue = ModReviewQueue(dir)
            queue.enqueue(zip, "First", "nexus", "50535", "178239", "job-a")
            queue.enqueue(zip, "Second", "nexus", "50535", "190561", "job-b")
            assertEquals(2, queue.pendingCount())
            assertEquals("178239", queue.receipt().fileId)
            assertEquals("50535", queue.receipt().modId)
            assertEquals(64, queue.receipt().sha256.length)
            assertEquals("job-a", queue.receipt().jobId)
            queue.clear()
            assertEquals(1, queue.pendingCount())
            assertEquals("190561", queue.receipt().fileId)
            queue.clear()
            assertFalse(queue.hasPending())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun stagedArchiveChecksumRejectsTamperingWithoutInstalling() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "cbnx02-tamper-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            val input = File(dir, "fixture.txt").apply { writeText("known fake bytes") }
            val queue = ModReviewQueue(dir)
            queue.enqueue(input, "Synthetic", "nexus", "50535", "178239", "test-job")
            assertNotNull(queue.archive())
            File(dir, "mod-review-pending.zip").appendText("!tampered!")
            assertNull(queue.archive())
            assertTrue(queue.hasPending()) // remain visible so it can be discarded
        } finally { dir.deleteRecursively() }
    }

    @Test fun terminalInstallIsNotOverwrittenByServiceCancellation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val journal = ModDownloadJournal(context)
        val id = journal.create("Synthetic completion", "nexus", "50535", "178239")
        try {
            assertTrue(journal.update(id, "DOWNLOADING"))
            assertTrue(journal.update(id, "VALIDATING"))
            assertTrue(journal.update(id, "INSTALLING"))
            assertTrue(journal.update(id, "INSTALLED", detail = "Installed successfully"))
            journal.cancelIfActive(id, "Late service destruction")
            assertEquals("INSTALLED", journal.list().first { it.id == id }.status)
        } finally { journal.update(id, "DISCARDED", detail = "Test cleanup") }
    }

    @Test fun journalRetainsFileIdentityWithoutBearerUrl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val journal = ModDownloadJournal(context)
        val id = journal.create("Synthetic Mod", "nexus", "50535", "178239")
        try {
            journal.update(id, "DOWNLOADING", 1024, 4096, "Downloading archive")
            val job = journal.list().first { it.id == id }
            assertEquals("178239", job.fileId)
            assertEquals(1024L, job.received)
            assertEquals("DOWNLOADING", job.status)
        } finally {
            journal.update(id, "DISCARDED", detail = "Synthetic test finished")
        }
    }
    @Test fun ordinaryReviewSurvivesPreviewFailureAndDiscardsOnlyExactHead() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val suffix = "review-hf-${System.nanoTime()}"
        val root = File(base.cacheDir, suffix).apply { mkdirs() }
        val privateDir = File(root, "private").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = privateDir
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences("${suffix}_$name", mode)
        }
        val journal = ModDownloadJournal(context)
        val queue = ModReviewQueue(privateDir)
        val store = ViewModelStore()
        lateinit var vm: ModManagerViewModel
        fun await(predicate: (ModManagerState) -> Boolean): ModManagerState {
            val deadline = android.os.SystemClock.elapsedRealtime() + 15000L
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                val state = vm.state.value
                if (predicate(state)) return state
                Thread.sleep(25)
            }
            val state = vm.state.value
            throw AssertionError("Review did not settle: ${state.pendingReviewError} / ${state.importMessage}")
        }
        fun stage(file: File, name: String, fileId: String): String {
            val id = journal.create(name, "nexus", "50535", fileId)
            assertTrue(journal.update(id, "DOWNLOADING"))
            assertTrue(journal.update(id, "VALIDATING"))
            queue.enqueue(file, name, "nexus", "50535", fileId, id, batchManaged = false)
            assertTrue(journal.update(id, "REVIEW_REQUIRED"))
            return id
        }
        try {
            // A broken unrelated userscript store must not affect ordinary downloads.
            File(privateDir, "userscript-batch-runs-v1").mkdirs()
            File(privateDir, "userscript-batch-runs-v1/unrelated.run").writeText("invalid")
            val invalid = File(root, "invalid.zip").apply { writeText("not a ZIP") }
            val valid = File(root, "valid.zip")
            ZipOutputStream(valid.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("Fixture/manifest.json"))
                zip.write("""{"Name":"Fixture","Author":"Test","Version":"1.0.0","UniqueID":"Test.ReviewHotfix"}""".toByteArray())
                zip.closeEntry()
            }
            val first = stage(invalid, "Invalid", "178239")
            val second = stage(valid, "Valid", "178240")
            val manager = ModFileManager(context, ModManifestParser(), File(root, "Mods").apply { mkdirs() })
            instrumentation.runOnMainSync {
                val factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        ModManagerViewModel(context, manager, ModDataStore(context), SmapiUpdateChecker(OkHttpClient())) as T
                }
                vm = ViewModelProvider(store, factory)[ModManagerViewModel::class.java]
                assertFalse(vm.state.value.isPreparingReview)
                vm.refreshSafetyState()
            }
            val broken = await { it.pendingJobId == first && it.canDiscardReviewed && it.pendingReviewError != null }
            assertFalse(broken.canInstallReviewed)
            instrumentation.runOnMainSync { vm.discardPendingReview(broken) }
            val ready = await { it.pendingJobId == second && it.canInstallReviewed }
            assertEquals("DISCARDED", journal.list().single { it.id == first }.status)
            assertEquals("REVIEW_REQUIRED", journal.list().single { it.id == second }.status)
            assertEquals("Test.ReviewHotfix", ready.pendingPreview?.changes?.single()?.uniqueId)
            instrumentation.runOnMainSync { vm.discardPendingReview(broken) }
            await { !it.isPreparingReview && !it.isApplyingReview && it.importMessage?.startsWith("Cannot discard:") == true }
            assertEquals(second, queue.headReceipt()?.jobId)
            assertEquals("REVIEW_REQUIRED", journal.list().single { it.id == second }.status)
            // Open the local library once, leave it, then commit one reviewed mod
            // through the shared file manager as Downloads would.
            instrumentation.runOnMainSync { vm.setLocalInventoryVisible(true) }
            await { !it.isLoading && it.error == null }
            instrumentation.runOnMainSync { vm.setLocalInventoryVisible(false) }
            val malformed = File(root, "Mods/Unrelated/manifest.json")
            malformed.parentFile!!.mkdirs()
            malformed.writeText("""{"UniqueID":"Test.Unrelated"}""")
            val preview = manager.previewFromZip(valid)
            val result = manager.installFromZip(valid, preview.approvalKey)
            assertTrue(result is com.sdvsync.mods.models.InstallResult.Success)
            await { it.installedMods.any { mod -> mod.manifest.uniqueID == "Test.ReviewHotfix" } }
            // Navigation is deliberately cache-only, including after an install
            // while hidden. An external edit becomes visible on explicit Refresh.
            val cached = requireNotNull(manager.cachedDisplayInventory())
            val external = File(root, "Mods/External/manifest.json")
            external.parentFile!!.mkdirs()
            external.writeText("""{"Name":"External","Author":"Test","Version":"1.0.0","UniqueID":"Test.External"}""")
            instrumentation.runOnMainSync {
                vm.setLocalInventoryVisible(true)
                val reopened = vm.state.value
                assertFalse("Re-entry must not start a full inventory load", reopened.isLoading)
                assertTrue(reopened.installedMods.any { it.manifest.uniqueID == "Test.ReviewHotfix" })
                assertFalse(reopened.installedMods.any { it.manifest.uniqueID == "Test.External" })
                assertSame("Re-entry must reuse the shared snapshot", cached, manager.cachedDisplayInventory())
            }
            instrumentation.runOnMainSync { vm.loadInstalledMods() }
            val refreshed = await { !it.isLoading && it.error == null &&
                it.installedMods.any { mod -> mod.manifest.uniqueID == "Test.External" } }
            assertTrue("Explicit Refresh must publish a new inventory revision",
                requireNotNull(manager.cachedDisplayInventory()).revision > cached.revision)
            assertTrue(refreshed.installedMods.any { it.manifest.uniqueID == "Test.ReviewHotfix" })
            assertFalse(refreshed.installedMods.any { it.manifest.uniqueID == "Test.Unrelated" })
            assertTrue(malformed.isFile) // display must not modify invalid manifests

            // The strict transaction inventory remains fail-closed; cache tolerance
            // is display-only, and a content edit must invalidate the cached parse.
            assertTrue(runCatching { manager.listInstalledMods() }.isFailure)
            val oldTimestamp = external.lastModified()
            external.writeText(external.readText().replace("1.0.0", "1.0.1"))
            external.setLastModified(oldTimestamp)
            val latest = manager.listInstalledModsForDisplay()
            assertEquals("1.0.1", latest.single { it.manifest.uniqueID == "Test.External" }.manifest.version)
            assertTrue(latest.any { it.manifest.uniqueID == "Test.ReviewHotfix" })
            assertFalse(latest.any { it.manifest.uniqueID == "Test.Unrelated" })
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            base.deleteSharedPreferences("${suffix}_cinderbox_mod_download_journal_v1")
            root.deleteRecursively()
        }
    }
}

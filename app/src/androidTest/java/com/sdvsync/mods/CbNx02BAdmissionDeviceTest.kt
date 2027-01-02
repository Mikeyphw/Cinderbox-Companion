package com.sdvsync.mods

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.sdvsync.mods.api.NxmUriPolicy
import com.sdvsync.mods.api.NxmAdmissionDrain
import com.sdvsync.mods.api.NxmAdmissionQueue
import kotlinx.coroutines.runBlocking
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.api.NxmRecoveryLedger
import com.sdvsync.mods.api.NxmRecoveryPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic app-private journal fixtures. No Nexus network or live game data; nested install qualification uses cache-only fixtures. */
@RunWith(AndroidJUnit4::class)
class CbNx02BAdmissionDeviceTest {
    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val suffix = UUID.randomUUID().toString()
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("$name-hf02-$suffix", mode)
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(baseContext.cacheDir, "cbnx-hf02-$suffix").apply { mkdirs() }
    }
    private fun fixture() = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private fun journalForState(context: Context, status: String, file: String = "178239"): ModDownloadJournal {
        val journal = ModDownloadJournal(context)
        val id = journal.create("Offline synthetic", "nexus", "50535", file)
        if (status == "QUEUED") return journal
        assertTrue(journal.update(id, "DOWNLOADING"))
        if (status == "DOWNLOADING") return journal
        if (status == "PAUSED") { assertTrue(journal.update(id, "PAUSED")); return journal }
        assertTrue(journal.update(id, "VALIDATING"))
        if (status == "VALIDATING") return journal
        if (status == "INSTALLING") { assertTrue(journal.update(id, "INSTALLING")); return journal }
        assertTrue(journal.update(id, status))
        return journal
    }

    @Test fun allProtectedNexusStatesRefuseDuplicateAdmission() {
        for (status in listOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING",
                "PAUSED", "VERIFY_REQUIRED", "REVIEW_REQUIRED", "BLOCKED")) {
            val context = fixture()
            val journal = journalForState(context, status)
            val before = journal.list().size
            val outcome = ModDownloadJournal(context).admit("Same identity", "nexus", "50535", "178239")
            assertFalse("status=$status", outcome.accepted)
            assertEquals("status=$status", before, journal.list().size)
        }
    }

    private fun qualifyNestedModOperations() {
        val context = fixture()
        val root = context.filesDir
        val mods = File(root, "Mods").apply { mkdir() }
        val category = File(mods, "Content/Packs").apply { mkdirs() }
        val manager = ModFileManager(context, ModManifestParser(), mods)
        fun archive(version: String): File = File(root, "fixture.zip").also { file ->
            java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("Alpha/manifest.json"))
                zip.write("""{"Name":"Alpha","Author":"Fixture","Version":"$version","Description":"Test","UniqueID":"Fixture.Alpha"}""".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("Alpha/new.txt"))
                zip.write(version.toByteArray())
                zip.closeEntry()
            }
        }
        try {
            val first = archive("1.0.0")
            val add = manager.previewFromZip(first, category = "Content/Packs")
            assertEquals("Content/Packs/Alpha", add.changes.single().folder)
            assertTrue(manager.installFromZip(first, add.approvalKey, category = "Content/Packs") is com.sdvsync.mods.models.InstallResult.Success)
            val leaf = File(category, "Alpha")
            File(leaf, "stale.txt").writeText("keep")
            File(leaf, "config.json").writeText("{}")
            val second = archive("2.0.0")
            val merge = manager.previewFromZip(second, ModReplacementMode.MERGE_FILES)
            assertEquals("Content/Packs/Alpha", merge.changes.single().folder)
            assertTrue(manager.installFromZip(second, merge.approvalKey) is com.sdvsync.mods.models.InstallResult.Error)
            assertTrue(manager.installFromZip(second, merge.approvalKey, ModReplacementMode.MERGE_FILES) is com.sdvsync.mods.models.InstallResult.Success)
            assertTrue(File(leaf, "stale.txt").isFile)
            val clean = manager.previewFromZip(second, ModReplacementMode.CLEAN_REPLACE)
            assertTrue(manager.installFromZip(second, clean.approvalKey) is com.sdvsync.mods.models.InstallResult.Success)
            assertFalse(File(leaf, "stale.txt").exists())
            assertTrue(File(leaf, "config.json").isFile)
            assertTrue(manager.disableMod("Content/Packs/Alpha"))
            assertFalse(manager.listInstalledMods().single().enabled)
            assertTrue(manager.enableMod("Content/Packs/.Alpha"))
            val other = File(mods, "Other/Alpha").apply { mkdirs() }
            File(leaf, "manifest.json").copyTo(File(other, "manifest.json"))
            assertEquals(2, manager.listInstalledMods().size)
            assertTrue(runCatching { manager.previewFromZip(second) }.isFailure)
            assertTrue(manager.removeMod("Other/Alpha"))
            assertTrue(manager.removeMod("Content/Packs/Alpha"))
            assertTrue(category.isDirectory)
            val retained = manager.listRetainedSnapshots().first { it.folder == "Content/Packs/Alpha" }
            assertTrue(manager.restoreSnapshot(retained.id))
            assertEquals("Content/Packs/Alpha", manager.listInstalledMods().single().folderName)
        } finally { root.deleteRecursively() }
    }

    @Test fun differentExactFileCanAdmitWithoutModLevelLock() {
        qualifyNestedModOperations()
        val context = fixture()
        journalForState(context, "PAUSED")
        // US03: use isolated preferences and the real journal, with no network or service start.
        val state = MutableStateFlow(NxmRecoveryLedger.Snapshot())
        val ledger = NxmRecoveryLedger(context, state)
        // Android's standard external VIEW shape, with synthetic authorization only.
        val now = System.currentTimeMillis() / 1000
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(
            "nxm://stardewvalley/mods/50535/files/190561?key=a%2Bb%2Fc%3D&expires=${now + 120}&user_id=42"))
        val parsed = requireNotNull(NxmUriPolicy.parse(intent.data.toString(), now))
        assertEquals("a+b/c=", parsed.key)
        assertEquals("190561", parsed.fileId)
        assertTrue(ledger.begin(parsed.modId, parsed.fileId))
        val requestedId = ledger.prepareDispatch("50535", "190561")!!
        val journal = ModDownloadJournal(context)
        val next = journal.admit("Another exact file", "nexus", "50535", "190561", requestedId)
        assertTrue(next.userMessage, next.accepted)
        assertEquals(requestedId, next.jobId)
        assertEquals("190561", journal.list().first { it.id == next.jobId }.fileId)
        assertFalse(journal.admit("Collision", "nexus", "50535", "190562", requestedId).accepted)
        assertFalse(journal.admit("Invalid id", "nexus", "50535", "190562", "bad-id").accepted)
        val second = Intent(Intent.ACTION_VIEW, Uri.parse(
            "nxm://stardewvalley/mods/50535/files/190563?key=other&expires=${now + 120}&user_id=42"))
        val secondParsed = requireNotNull(NxmUriPolicy.parse(second.data.toString(), now))
        assertTrue(ledger.begin(secondParsed.modId, secondParsed.fileId))
        // Simulate process restart without a completion write for the dispatched request.
        journal.markInterrupted()
        val recovered = MutableStateFlow(NxmRecoveryLedger.Snapshot())
        NxmRecoveryLedger(context, recovered)
        assertEquals(NxmRecoveryPolicy.Phase.RECORDED,
            recovered.value.rows.single { it.fileId == "190561" }.phase)
        assertEquals(NxmRecoveryPolicy.Phase.REAUTH_REQUIRED,
            recovered.value.rows.single { it.fileId == "190563" }.phase)
        val raw = context.getSharedPreferences("cbus03_nxm_requests_v1", Context.MODE_PRIVATE)
            .getString("rows", "")!!
        val json = org.json.JSONArray(raw)
        for (index in 0 until json.length()) {
            assertEquals(setOf("id", "modId", "fileId", "phase"),
                json.getJSONObject(index).keys().asSequence().toSet())
        }
        val corrupt = fixture()
        assertTrue(corrupt.getSharedPreferences("cbus03_nxm_requests_v1", Context.MODE_PRIVATE)
            .edit().putString("rows", "corrupt").commit())
        val broken = MutableStateFlow(NxmRecoveryLedger.Snapshot())
        assertFalse(NxmRecoveryLedger(corrupt, broken).begin("50535", "190561"))
        assertFalse(broken.value.available)
        qualifySharedDrainAndReviewRecovery()
    }

    /** US06: exercise the production drain against real private ledger, native journal and review queue. */
    private fun qualifySharedDrainAndReviewRecovery() = runBlocking {
        val context = fixture()
        val state = MutableStateFlow(NxmRecoveryLedger.Snapshot())
        val ledger = NxmRecoveryLedger(context, state)
        val journal = ModDownloadJournal(context)
        val queue = NxmAdmissionQueue()
        val now = System.currentTimeMillis() / 1000
        for (file in 1..4) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(
                "nxm://stardewvalley/mods/50535/files/${file}?key=synthetic&expires=${now + 120}"))
            val request = requireNotNull(NxmUriPolicy.parse(intent.data.toString(), now))
            assertEquals(if (file == 1) NxmAdmissionQueue.Offer.START_WORKER else NxmAdmissionQueue.Offer.QUEUED,
                queue.offer(request) { ledger.begin(request.modId, request.fileId) })
        }
        val review = ModReviewQueue(context.filesDir)
        val input = File(context.filesDir, "fixture.txt").apply { writeText("synthetic bytes") }
        NxmAdmissionDrain(queue, { parsed ->
            if (parsed.fileId == "1") throw java.io.IOException("offline synthetic")
            NxmAdmissionDrain.Resolved("https://example.invalid", "Synthetic")
        }, { parsed -> ledger.prepareDispatch(parsed.modId, parsed.fileId) },
            { parsed, _, id ->
                val admitted = journal.admit("Synthetic", "nexus", parsed.modId, parsed.fileId, id)
                assertTrue(admitted.accepted)
                if (parsed.fileId == "2") {
                    assertTrue(journal.update(id, "DOWNLOADING"))
                    assertTrue(journal.update(id, "VALIDATING"))
                    review.enqueue(input, "Synthetic", "nexus", parsed.modId, parsed.fileId, id)
                    assertTrue(journal.update(id, "REVIEW_REQUIRED"))
                }
                admitted
            }, { parsed, receipt -> ledger.complete(parsed.modId, parsed.fileId, receipt) },
            now = { now }).drain()
        assertEquals(3, journal.list().size)
        assertEquals(NxmRecoveryPolicy.Phase.REAUTH_REQUIRED, state.value.rows.single { it.fileId == "1" }.phase)
        val reviewed = state.value.rows.single { it.fileId == "2" }
        assertEquals(reviewed.id, review.receipt().jobId)
        assertEquals("2", review.receipt().fileId)
        assertNotNull(review.archive())
        assertFalse(journal.admit("Duplicate", "nexus", "50535", "2").accepted)
        File(context.filesDir, "mod-review-pending.zip").appendText("tampered")
        assertNull(review.archive())
        assertTrue(review.hasPending())
        journal.markInterrupted()
        val restarted = MutableStateFlow(NxmRecoveryLedger.Snapshot())
        NxmRecoveryLedger(context, restarted)
        for (file in listOf("2", "3", "4")) {
            val row = restarted.value.rows.single { it.fileId == file }
            assertEquals(NxmRecoveryPolicy.Phase.RECORDED, row.phase)
            assertEquals(row.id, NxmRecoveryPolicy.exactReceipt(row, journal.list())?.id)
        }
        assertEquals("REVIEW_REQUIRED", journal.list().single { it.id == reviewed.id }.status)
        assertEquals(2, journal.list().count { it.status == "INTERRUPTED" })
    }

    @Test fun multipleJournalInstancesAdmitSameFileOnlyOnce() {
        val context = fixture()
        val executor = Executors.newFixedThreadPool(8)
        try {
            val futures = (1..24).map { executor.submit<ModDownloadAdmission> {
                ModDownloadJournal(context).admit("Concurrent", "nexus", "50535", "178239")
            } }
            assertEquals(1, futures.count { it.get().accepted })
            assertEquals(1, ModDownloadJournal(context).list().count { it.fileId == "178239" })
        } finally { executor.shutdownNow() }
    }

    @Test fun crashDuringInstallationIsVerifyOnlyEvenWithApprovalOff() {
        val context = fixture()
        val journal = journalForState(context, "INSTALLING")
        val id = journal.list().first().id
        journal.markInterrupted()
        assertEquals("VERIFY_REQUIRED", journal.list().first().status)
        assertFalse(journal.update(id, "INSTALLED"))
        assertFalse(journal.update(id, "DOWNLOADING"))
        assertFalse(journal.admit("Same file", "nexus", "50535", "178239").accepted)
    }

    @Test fun durableReviewReceiptBlocksAdmissionEvenWithoutJournalRow() {
        val context = fixture()
        val input = File(context.filesDir, "synthetic.txt").apply { writeText("not a real archive") }
        val review = ModReviewQueue(context.filesDir)
        review.enqueue(input, "Synthetic", "nexus", "50535", "178239", "lost-journal-row")
        val outcome = ModDownloadJournal(context).admit("Same exact file", "nexus", "50535", "178239")
        assertEquals("REVIEW_PENDING", outcome.reason)
        assertTrue(ModDownloadJournal(context).admit("Other exact file", "nexus", "50535", "190561").accepted)
    }

    @Test fun terminalAndUncertainStatesRejectLateWorkerWrites() {
        for (status in listOf("INSTALLED", "VERIFY_REQUIRED")) {
            val journal = journalForState(fixture(), "INSTALLING")
            val id = journal.list().first().id
            assertTrue(journal.update(id, status))
            journal.cancelIfActive(id, "Late service shutdown")
            journal.markJobInterrupted(id)
            assertFalse(journal.update(id, "DOWNLOADING"))
            assertEquals(status, journal.list().first().status)
        }
    }
    @Test fun timeoutReconcilesOnlyOwnedJobsAndNeverReplaysCommit() {
        val context = fixture()
        val journal = ModDownloadJournal(context)
        fun create(file: String, status: String): String =
            journalForState(context, status, file).list().single { it.fileId == file }.id
        val queued = create("178241", "QUEUED")
        val paused = create("178242", "PAUSED")
        val transfer = create("178243", "DOWNLOADING")
        val validating = create("178244", "VALIDATING")
        val installing = create("178245", "INSTALLING")
        val installed = create("178246", "INSTALLED")
        val review = create("178247", "REVIEW_REQUIRED")
        val unrelated = create("178248", "QUEUED")
        val owned = setOf(queued, paused, transfer, validating, installing, installed, review)
        journal.markJobsInterrupted(owned)
        journal.markJobsInterrupted(owned)
        val states = journal.list().associate { it.id to it.status }
        for (id in listOf(queued, paused, transfer)) {
            assertEquals("INTERRUPTED", states[id])
            assertFalse(journal.resumePaused(id))
            assertFalse(journal.update(id, "DOWNLOADING"))
        }
        assertEquals("VERIFY_REQUIRED", states[validating])
        assertEquals("VERIFY_REQUIRED", states[installing])
        assertFalse(journal.update(installing, "INSTALLED"))
        assertEquals("INSTALLED", states[installed])
        assertEquals("REVIEW_REQUIRED", states[review])
        assertEquals("QUEUED", states[unrelated])
    }
}

package com.sdvsync.mods

import com.sdvsync.mods.models.ModDownloadState
import com.sdvsync.mods.models.RemoteModFile
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadPresentationTest {
    private val file = RemoteModFile("123", "Exact", "1", 100, true, "MAIN", 1)
    private fun record(id: String = "one", source: String = "nexus", mod: String = "42",
                       file: String = "123", status: String = "DOWNLOADING", time: Long = 1) =
        ModDownloadRecord(id, "Example", source, mod, file, status, 20, 100, time, time, "")

    @Test fun exactIdentityNeverSubstitutesOrAcceptsDuplicates() {
        assertEquals(file, NexusDownloadPresentation.exactFile("42", "123", listOf(file)))
        assertNull(NexusDownloadPresentation.exactFile("42", "124", listOf(file)))
        assertNull(NexusDownloadPresentation.exactFile("42", "123", listOf(file, file)))
        assertNull(NexusDownloadPresentation.exactFile("0", "123", listOf(file)))
        assertNull(NexusDownloadPresentation.exactFile("42", "0123", listOf(file.copy(fileId = "0123"))))
    }

    @Test fun projectionIgnoresOtherSourcesModsAndFiles() {
        val exact = record(time = 2)
        val newer = record(id = "new", status = "REVIEW_REQUIRED", time = 3)
        val scoped = NexusDownloadPresentation.scopedRecords("nexus", "42",
            listOf(exact, newer, record(mod = "43", time = 8), record(source = "other", time = 9),
                record(file = "124", time = 10)))
        assertEquals(3, scoped.size)
        assertEquals(newer, NexusDownloadPresentation.latestForFile("123", scoped))
        assertNull(NexusDownloadPresentation.latestForFile("999", scoped))
        val progress = NexusDownloadPresentation.progress(exact)
        assertEquals(ModDownloadState.DOWNLOADING, progress.state)
        assertEquals(20L, progress.downloadedBytes)
        assertEquals(100L, progress.totalBytes)
    }

    @Test fun unresolvedJobsRemainProtectedWhileTerminalAttemptsCanBeRetried() {
        for (status in listOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "PAUSED",
                "REVIEW_REQUIRED", "BLOCKED", "VERIFY_REQUIRED")) {
            assertTrue(status, NexusDownloadPresentation.blocksNewAdmission(record(status = status)))
        }
        for (status in listOf("FAILED", "INSTALLED", "COMPLETED", "CANCELLED", "DISCARDED")) {
            assertFalse(status, NexusDownloadPresentation.blocksNewAdmission(record(status = status)))
        }
        assertFalse(NexusDownloadPresentation.blocksNewAdmission(null))
    }
}

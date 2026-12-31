package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveImportRecoveryDeviceTest {
    @Test fun importReceiptSurvivesReviewConsumptionAndInterruptedPromotion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "import-recovery-").toFile()
        try {
            val archive = File(root, "fixture.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val id = UUID.randomUUID().toString()
            val first = "$id-0-0"
            val second = "$id-0-1"
            val queue = ModReviewQueue(root)
            queue.enqueue(archive, "First", "local", "", importKey = first)
            queue.enqueue(archive, "Second", "local", "", importKey = second)
            assertTrue(queue.importAdmitted(first))
            assertEquals("", queue.receipt().jobId)
            queue.deferHead(queue.receipt())
            assertEquals(second, queue.receipt().importKey)
            queue.deferHead(queue.receipt())
            assertEquals(first, queue.receipt().importKey)
            // Simulate a process dying after the archive move but before receipt move.
            val backlog = File(root, "mod-review-backlog")
            val next = backlog.listFiles()!!.single { it.name.endsWith(".zip") }
            val base = next.name.removeSuffix(".zip")
            File(root, "mod-review-pending.zip").delete()
            File(root, "mod-review-pending.properties").delete()
            File(root, ".mod-review-promotion").writeText(base)
            assertTrue(next.renameTo(File(root, "mod-review-pending.zip")))
            val reopened = ModReviewQueue(root)
            assertEquals(second, reopened.headReceipt()!!.importKey)
            assertTrue(reopened.importAdmitted(first))
            assertTrue(reopened.importAdmitted(second))
            assertEquals(1, reopened.pendingCount())
            reopened.clear()
            assertTrue(reopened.importAdmitted(second))
            reopened.forgetImportAdmissions(id)
            assertFalse(reopened.importAdmitted(first))
        } finally { root.deleteRecursively() }
    }
}

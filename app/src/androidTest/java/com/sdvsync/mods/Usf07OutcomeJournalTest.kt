package com.sdvsync.mods

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Usf07OutcomeJournalTest {
    @Test fun clearingHistoryPreservesExactInstalledAndDiscardedOutcomes() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "usf07-").toFile()
        val prefName = "usf07-" + UUID.randomUUID()
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefName, Context.MODE_PRIVATE)
        }
        try {
            val items = listOf("1:2", "3:4")
            val batch = UserscriptBatchRegistry.digest(items)
            val registry = UserscriptBatchRegistry(File(root, "userscript-batches-v1"))
            fun register(route: String, extra: Map<String, String> = emptyMap()) {
                assertEquals(200, registry.handle(route, mapOf("x-cb-batch" to batch) + extra).status)
            }
            register("POST /usf3/begin", mapOf("x-cb-total" to "2"))
            register("POST /usf3/page", mapOf("x-cb-offset" to "0", "x-cb-items" to items.joinToString(",")))
            register("POST /usf3/commit")
            val first = UUID.randomUUID().toString()
            val second = UUID.randomUUID().toString()
            val runs = File(root, "userscript-batch-runs-v1").apply { mkdirs() }
            File(runs, "$batch.run").writeText("cb-usf6\n$batch\n0\n1 0\n1:2 REVIEW $first 1 0 0\n3:4 REVIEW $second 1 0 1\n")
            val journal = ModDownloadJournal(context)
            for ((id, pair) in listOf(first to items[0], second to items[1])) {
                val (mod, file) = pair.split(":")
                assertEquals(id, journal.admit("Fixture", "nexus", mod, file, id).jobId)
                for (stage in listOf("DOWNLOADING", "VALIDATING", "REVIEW_REQUIRED"))
                    assertTrue(journal.update(id, stage))
            }
            assertTrue(journal.update(first, "INSTALLED"))
            assertTrue(journal.update(second, "DISCARDED"))
            journal.clearHistory()
            assertTrue(journal.list().isEmpty())
            val store = UserscriptOutcomeStore(root)
            assertEquals("INSTALLED", store.lookup(batch, 0, first, "1", "2"))
            assertEquals("DISCARDED", store.lookup(batch, 1, second, "3", "4"))
            assertNull(store.lookup(batch, 0, UUID.randomUUID().toString(), "1", "2"))
        } finally {
            base.deleteSharedPreferences(prefName)
            root.deleteRecursively()
        }
    }
}

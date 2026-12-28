package com.sdvsync.saves

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated retained snapshot directory; no production Saves or Steam connection. */
@RunWith(AndroidJUnit4::class)
class WorkspaceBackupIndexDeviceTest {
    @Test fun indexDoesNotCreateFoldersAndIncludesBackupOnlyFarm() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "work06-backup-index-").toFile()
        try {
            val context = object : ContextWrapper(base) {
                override fun getFilesDir(): File = root
            }
            val manager = SaveBackupManager(context)
            assertTrue(manager.listRetainedSaveGroups().isEmpty())
            assertFalse(File(root, "backups").exists())
            val snapshot = File(root, "backups/DeletedFarm_123/retained").apply { mkdirs() }
            File(snapshot, "SaveGameInfo").writeText("synthetic")
            File(root, "backups/EmptyFarm_456").mkdirs()
            assertEquals(mapOf("DeletedFarm_123" to 1), manager.listRetainedSaveGroups())
            assertEquals("synthetic", File(snapshot, "SaveGameInfo").readText())
        } finally { root.deleteRecursively() }
    }
}

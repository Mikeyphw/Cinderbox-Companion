package com.sdvsync.console

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic private data only; never opens game storage or privileged providers. */
@RunWith(AndroidJUnit4::class)
class ConsoleHistoryDeviceTest {
    @Test fun boundedDescriptorWindowAndRotationWitnessRoundTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "console-test-${UUID.randomUUID()}")
        try {
            file.writeText("first\n".repeat(30000) + "last\n")
            val window = FileInputStream(file).use { ConsoleLogFiles.window(it, "Desktop ErrorLogs") }
            assertEquals(LogWindow.WINDOW, window.bytes.size)
            assertEquals(file.length(), window.size)
            assertTrue(window.start > 0)
            val wire = ConsoleLogFiles.encode(window)
            val decoded = ConsoleLogFiles.decode(wire)!!
            assertEquals(window.identity, decoded.identity)
            assertArrayEquals(window.bytes, decoded.bytes)
            assertTrue(runCatching { ConsoleLogFiles.decode(wire + byteArrayOf(0)) }.isFailure)
        } finally { file.delete() }
    }

    @Test fun completeSnapshotRoundTripRejectsReplacedFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "console-upload-${UUID.randomUUID()}")
        val replacement = File(context.cacheDir, "console-replacement-${UUID.randomUUID()}")
        val source = "Desktop ErrorLogs"
        try {
            file.writeText("SMAPI header\nold line\n")
            val observed = FileInputStream(file).use { ConsoleLogFiles.window(it, source) }
            file.appendText("new line\n")
            val snapshot = FileInputStream(file).use { ConsoleLogFiles.completeUpload(it, source) }
            val encoded = ConsoleLogFiles.encodeComplete(snapshot)
            assertArrayEquals(file.readBytes(), ConsoleLogFiles.decodeComplete(encoded).verifiedBytes(observed))
            assertTrue(runCatching { ConsoleLogFiles.decodeComplete(encoded + byteArrayOf(1)) }.isFailure)
            replacement.writeBytes(file.readBytes())
            val different = FileInputStream(replacement).use { ConsoleLogFiles.completeUpload(it, source) }
            assertTrue(runCatching { different.verifiedBytes(observed) }.isFailure)
        } finally { file.delete(); replacement.delete() }
    }

    @Test fun historySurvivesReopenAndClearRetainsOnlyCurrent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.cacheDir, "console-history-${UUID.randomUUID()}")
        try {
            val store = ConsoleHistory(folder)
            val session = ConsoleSession(UUID.randomUUID().toString(), "Desktop ErrorLogs",
                1, 2, listOf("first", "last"), ended = "Log rotated")
            val current = session.copy(id = UUID.randomUUID().toString(), ended = null, updatedAt = 3)
            store.save(session); store.save(current)
            val loaded = ConsoleHistory(folder).load()
            assertEquals(listOf("first", "last"), loaded.single { it.id == session.id }.lines)
            assertEquals("Previous observation ended", loaded.single { it.id == current.id }.ended)
            store.clearExcept(current.id)
            assertEquals(listOf(current.id), store.load().map { it.id })
        } finally { folder.deleteRecursively() }
    }
}

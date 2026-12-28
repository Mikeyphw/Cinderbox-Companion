package com.sdvsync.fileaccess

import com.sdvsync.mods.BatchPhysicalPlan
import com.sdvsync.mods.BatchRoot
import com.sdvsync.mods.BatchStep
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files

class ArchiveWireTest {
    private fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("archive-wire").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }
    private fun frame(write: (DataOutputStream) -> Unit): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use(write)
    }.toByteArray()
    private fun decode(bytes: ByteArray, target: File, max: Long = 1024) {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            ArchiveWire.readTree(input, target, ArchiveWire.Budget(max)); ArchiveWire.requireEnd(input)
        }
    }
    @Test fun roundTripNestedFilesAndEmptyDirectories() = withRoot { root ->
        val src = File(root, "source").apply { mkdir() }
        File(src, "Data").mkdir(); File(src, "Data/empty").mkdir(); File(src, "Data/blob").writeBytes(byteArrayOf(0, 1, -1))
        File(src, "manifest.json").writeText("{}")
        val dest = File(root, "dest")
        decode(frame { ArchiveWire.writeTree(it, src, ArchiveWire.Budget(1024)) }, dest)
        assertEquals(ArchiveWire.nodes(src), ArchiveWire.nodes(dest))
        assertArrayEquals(File(src, "Data/blob").readBytes(), File(dest, "Data/blob").readBytes())
        assertTrue(File(dest, "Data/empty").isDirectory)
    }
    @Test fun traversalAndAbsoluteNamesRejected() = withRoot { root ->
        for ((i, name) in listOf("../escape", "/absolute", "a/../../escape", "a\\b").withIndex()) {
            val bytes = frame { it.writeInt(1); it.writeUTF(name); it.writeBoolean(false); it.writeLong(0) }
            assertTrue(runCatching { decode(bytes, File(root, "dest$i")) }.isFailure)
        }
        assertFalse(File(root, "escape").exists())
    }
    @Test fun duplicateAndCaseMismatchedParentRejected() = withRoot { root ->
        val bytes = frame {
            it.writeInt(2); it.writeUTF("Data"); it.writeBoolean(true); it.writeLong(0)
            it.writeUTF("data/file"); it.writeBoolean(false); it.writeLong(0)
        }
        assertTrue(runCatching { decode(bytes, File(root, "one")) }.isFailure)
        val duplicate = frame {
            it.writeInt(2); repeat(2) { _ -> it.writeUTF("same"); it.writeBoolean(false); it.writeLong(0) }
        }
        assertTrue(runCatching { decode(duplicate, File(root, "two")) }.isFailure)
    }
    @Test fun truncatedPayloadAndBudgetOverflowRejected() = withRoot { root ->
        val bytes = frame { it.writeInt(1); it.writeUTF("file"); it.writeBoolean(false); it.writeLong(10); it.writeByte(1) }
        assertTrue(runCatching { decode(bytes, File(root, "short")) }.isFailure)
        assertTrue(runCatching { decode(bytes, File(root, "over"), 5) }.isFailure)
        val budget = ArchiveWire.Budget(20, 5)
        assertTrue(runCatching { budget.add(6) }.isFailure)
    }
    @Test fun symlinkExportRejected() = withRoot { root ->
        val src = File(root, "src").apply { mkdir() }; val outside = File(root, "outside").apply { writeText("secret") }
        Files.createSymbolicLink(File(src, "link").toPath(), outside.toPath())
        assertTrue(runCatching { frame { ArchiveWire.writeTree(it, src, ArchiveWire.Budget(1024)) } }.isFailure)
    }
    @Test fun planRootAndHashesRoundTrip() {
        val plan = BatchPhysicalPlan("00000000-0000-0000-0000-000000000001", BatchRoot("/fixed/mods", "dev-ino"),
            listOf(BatchStep("Group/Mod", true, "a".repeat(64), "b".repeat(64))))
        DataInputStream(ByteArrayInputStream(frame { ArchiveWire.writePlan(it, plan) })).use {
            assertEquals(plan, ArchiveWire.readPlan(it)); ArchiveWire.requireEnd(it)
        }
    }
    @Test fun mergeRejectsCaseAndDirectoryCollisions() = withRoot { root ->
        File(root, "Data").mkdir(); File(root, "Data/item").writeText("new")
        val collision = ArchiveWire.Target(true, listOf(ArchiveWire.Node("data", true)))
        assertTrue(runCatching { collision.validateMerge(root) }.isFailure)
        val kind = ArchiveWire.Target(true, listOf(ArchiveWire.Node("Data", false)))
        assertTrue(runCatching { kind.validateMerge(root) }.isFailure)
    }
}

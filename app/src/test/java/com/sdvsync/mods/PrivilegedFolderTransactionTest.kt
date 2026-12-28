package com.sdvsync.mods

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercises the real shared physical engine and private journal with a fake transport.
 * Does not touch Android shared storage or request root in a test. */
class PrivilegedFolderTransactionTest {
    @get:Rule val temp = TemporaryFolder()
    private val fingerprint = "a".repeat(64)
    private val moves = listOf(ProfileFolderMove("Alpha", ".Alpha"), ProfileFolderMove("Beta", ".Beta"))

    private class Loopback(private val root: File, override val id: String) : FolderTransactionBackend {
        private val physical = ModBulkTransaction(File(root.parentFile, "unused"), root)
        var loseCommitReply = false
        var disconnected = false
        override fun rootIdentity() = physical.physicalRootIdentity()
        override fun review(moves: List<ProfileFolderMove>, kind: BulkMoveKind) =
            physical.physicalReview(moves, kind)
        override fun validate(moves: List<ProfileFolderMove>, kind: BulkMoveKind) =
            physical.physicalValidate(moves, kind)

        override fun commit(review: BulkFolderReview) {
            if (loseCommitReply) {
                val first = review.moves.first()
                Files.move(File(root, first.from).toPath(), File(root, first.to).toPath())
                disconnected = true
                error("Transport lost after first rename")
            }
            physical.physicalCommit(review)
        }

        override fun rollback(moves: List<ProfileFolderMove>, hashes: List<String>,
                              kind: BulkMoveKind, rootKey: String): Boolean =
            !disconnected && physical.physicalRollback(moves, hashes, kind, rootKey)

        override fun inventory() = OrganizationInventory(emptyList(), emptyList(), false, id)
    }

    private fun fixture(): Pair<File, File> {
        val root = temp.newFolder("Mods")
        for (name in listOf("Alpha", "Beta")) {
            File(root, name).mkdir()
            File(root, "$name/manifest.json").writeText(name)
            File(root, "$name/config.json").writeText("original $name")
        }
        return temp.newFolder("private") to root
    }

    @Test fun privilegedCommitAndUndoUseSamePhysicalEngine() {
        val (privateDir, root) = fixture()
        val backend = Loopback(root, "SHIZUKU")
        val engine = ModBulkTransaction(privateDir, root, backend)
        val review = engine.review(moves, fingerprint)
        assertEquals("SHIZUKU", review.provider)
        assertEquals(2, engine.applyOrganization(review, fingerprint))
        assertEquals("original Alpha", File(root, ".Alpha/config.json").readText())
        assertFalse(File(root, "Alpha").exists())
        assertEquals("SHIZUKU", engine.undoProvider())
        assertTrue(engine.hasUndo())
        val undo = engine.reviewUndo(fingerprint)
        assertEquals(2, engine.applyOrganization(undo, fingerprint))
        assertEquals("original Alpha", File(root, "Alpha/config.json").readText())
        assertFalse(engine.hasPendingRecovery())
    }

    @Test fun interruptedWriteIsPinnedAndRecoverySurvivesReopen() {
        val (privateDir, root) = fixture()
        val rootTransport = Loopback(root, "ROOT").apply { loseCommitReply = true }
        val engine = ModBulkTransaction(privateDir, root, rootTransport)
        val review = engine.review(moves, fingerprint)
        assertTrue(runCatching { engine.applyOrganization(review, fingerprint) }.isFailure)
        assertTrue(engine.hasPendingRecovery())
        assertEquals("ROOT", engine.pendingProvider())
        assertTrue(File(root, ".Alpha").exists())
        assertFalse(ModBulkTransaction(privateDir, root).recoverOrganization())
        assertFalse(ModBulkTransaction(privateDir, root, Loopback(root, "SHIZUKU")).recoverOrganization())
        assertTrue(engine.hasPendingRecovery())
        val reopened = ModBulkTransaction(privateDir, root, Loopback(root, "ROOT"))
        assertTrue(reopened.recoverOrganization())
        assertEquals("original Alpha", File(root, "Alpha/config.json").readText())
        assertEquals("original Beta", File(root, "Beta/config.json").readText())
        assertFalse(reopened.hasPendingRecovery())
    }

    @Test fun staleBytesAndDestinationCollisionNeverCommit() {
        val (privateDir, root) = fixture()
        val engine = ModBulkTransaction(privateDir, root, Loopback(root, "SHIZUKU"))
        val review = engine.review(moves, fingerprint)
        File(root, "Beta/config.json").writeText("edited after review")
        assertTrue(runCatching { engine.applyOrganization(review, fingerprint) }.isFailure)
        assertFalse(engine.hasPendingRecovery())
        assertTrue(File(root, "Alpha").exists())
        val next = engine.review(moves, fingerprint)
        File(root, ".Alpha").mkdir()
        assertTrue(runCatching { engine.applyOrganization(next, fingerprint) }.isFailure)
        assertTrue(File(root, "Alpha").exists())
        assertTrue(File(root, ".Alpha").exists())
    }
}

package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real rename/journal engine; injected JVM parser avoids Android JSON stubs only. */
class ProfileToggleTransactionTest {
    @get:Rule val temp = TemporaryFolder()
    private val fingerprint = "a".repeat(64)
    private val moves = listOf(ProfileFolderMove("Alpha", ".Alpha"))
    private fun parser(text: String): ModManifest? =
        if (text.startsWith("Alpha")) ModManifest("Alpha", "Fixture", text.substringAfter(":"), "fixture.alpha", "")
        else null
    private fun fixture(): Pair<File, File> {
        val mods = temp.newFolder("Mods")
        val source = File(mods, "Alpha").apply { mkdir() }
        File(source, "manifest.json").writeText("Alpha:1")
        File(source, "asset.bin").writeText("original asset")
        return mods to temp.newFolder("private")
    }
    private fun engine(mods: File, privateDir: File) =
        ModBulkTransaction(privateDir, mods, manifestParser = ::parser)

    @Test fun selectedFolderRenameAndUndoPreserveAssets() {
        val (mods, privateDir) = fixture()
        val tx = engine(mods, privateDir)
        val review = tx.review(moves, fingerprint, BulkMoveKind.PROFILE_TOGGLE)
        assertEquals(1, review.manifestFingerprints.size)
        assertEquals(1, tx.applyOrganization(review, fingerprint))
        assertEquals("original asset", File(mods, ".Alpha/asset.bin").readText())
        assertFalse(File(mods, "Alpha").exists())
        assertFalse(tx.hasPendingRecovery())
        assertEquals(1, tx.applyOrganization(tx.reviewUndo(fingerprint), fingerprint))
        assertEquals("original asset", File(mods, "Alpha/asset.bin").readText())
    }

    @Test fun changedManifestAndNewDestinationAreRefusedBeforeJournal() {
        val (mods, privateDir) = fixture()
        val tx = engine(mods, privateDir)
        val review = tx.review(moves, fingerprint, BulkMoveKind.PROFILE_TOGGLE)
        File(mods, "Alpha/manifest.json").writeText("Alpha:2")
        assertTrue(runCatching { tx.applyOrganization(review, fingerprint) }.isFailure)
        assertFalse(tx.hasPendingRecovery())
        val next = tx.review(moves, fingerprint, BulkMoveKind.PROFILE_TOGGLE)
        File(mods, ".Alpha").mkdir()
        assertTrue(runCatching { tx.applyOrganization(next, fingerprint) }.isFailure)
        assertTrue(File(mods, "Alpha").isDirectory)
        assertTrue(File(mods, ".Alpha").isDirectory)
        assertFalse(tx.hasPendingRecovery())
    }

    @Test fun interruptedRenameIsRecoveredByOriginalJournalOnReopen() {
        val (mods, privateDir) = fixture()
        val tx = engine(mods, privateDir)
        tx.prepare(tx.review(moves, fingerprint, BulkMoveKind.PROFILE_TOGGLE))
        Files.move(File(mods, "Alpha").toPath(), File(mods, ".Alpha").toPath())
        val reopened = engine(mods, privateDir)
        assertTrue(reopened.hasPendingRecovery())
        assertTrue(reopened.recoverOrganization())
        assertTrue(File(mods, "Alpha").isDirectory)
        assertFalse(File(mods, ".Alpha").exists())
        assertFalse(reopened.hasPendingRecovery())
    }
}

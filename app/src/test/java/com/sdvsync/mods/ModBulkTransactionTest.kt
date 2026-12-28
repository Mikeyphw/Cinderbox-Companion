package com.sdvsync.mods

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** No live Mods directory, shell, Android device or game data: every test creates temp roots. */
class ModBulkTransactionTest {
    private data class Fixture(val root: File, val mods: File, val privateRoot: File) {
        fun manager() = ModBulkTransaction(privateRoot, mods)
        fun folder(name: String, content: String = name): File = File(mods, name).also {
            check(it.mkdir()); File(it, "manifest.json").writeText("{\"name\":\"$content\"}")
            check(File(it, "nested").mkdir())
            File(it, "nested/config.json").writeBytes(byteArrayOf(0, 1, 2, 3, 4, 127))
        }
        fun bytes(name: String): List<ByteArray> = listOf(
            File(mods, "$name/manifest.json").readBytes(),
            File(mods, "$name/nested/config.json").readBytes())
        fun clean() = root.deleteRecursively()
    }
    private fun fixture(): Fixture {
        val root = Files.createTempDirectory("m25-bulk-fixture-").toFile()
        val mods = File(root, "Mods").also { check(it.mkdir()) }
        val privateRoot = File(root, "private").also { check(it.mkdir()) }
        return Fixture(root, mods, privateRoot)
    }
    private val fingerprint = "c".repeat(64)
    private val moves = listOf(ProfileFolderMove("alpha", ".alpha"),
        ProfileFolderMove(".beta", "beta"))
    private fun assertBytes(a: List<ByteArray>, b: List<ByteArray>) {
        a.zip(b).forEach { (x, y) -> assertArrayEquals(x, y) }
    }

    @Test fun fullyAppliedChangesBothAndPreservesEveryFileByte() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val a = f.bytes("alpha"); val b = f.bytes(".beta")
            val tx = f.manager()
            val review = tx.review(moves, fingerprint)
            assertEquals(2, tx.apply(review, fingerprint))
            assertFalse(File(f.mods, "alpha").exists())
            assertFalse(File(f.mods, ".beta").exists())
            assertBytes(a, f.bytes(".alpha")); assertBytes(b, f.bytes("beta"))
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
            assertTrue(runCatching { tx.apply(review, fingerprint) }.isFailure)
        } finally { f.clean() }
    }

    @Test fun staleMetadataAndChangedBytesAreRefusedBeforeJournal() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager()
            val review = tx.review(moves, fingerprint)
            assertTrue(runCatching { tx.apply(review, "d".repeat(64)) }.isFailure)
            File(f.mods, "alpha/nested/config.json").appendText("changed")
            assertTrue(runCatching { tx.apply(review, fingerprint) }.isFailure)
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
            assertTrue(File(f.mods, "alpha").isDirectory)
            assertTrue(File(f.mods, ".beta").isDirectory)
        } finally { f.clean() }
    }

    @Test fun directChildInventoryDriftInvalidatesReview() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager(); val review = tx.review(moves, fingerprint)
            f.folder("unrelated")
            assertTrue(runCatching { tx.apply(review, fingerprint) }.isFailure)
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
        } finally { f.clean() }
    }

    @Test fun zeroAndTooManyAndConflictingPlansAreRejected() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager()
            assertTrue(runCatching { tx.review(emptyList(), fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(List(ModTreePaths.MAX_MOD_FOLDERS + 1) { ProfileFolderMove("alpha", ".alpha") }, fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("alpha", ".alpha"),
                ProfileFolderMove("alpha", ".alpha")), fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("alpha", ".beta")), fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("../alpha", ".alpha")), fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("alpha", "alpha")), fingerprint) }.isFailure)
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("alpha", "/absolute")), fingerprint) }.isFailure)
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
        } finally { f.clean() }
    }

    @Test fun moreThan512MovesCanBePreflightedWithoutChangingFolders() {
        val f = fixture()
        try {
            val many = (0 until 600).map { i ->
                f.folder("mod$i"); ProfileFolderMove("mod$i", ".mod$i") }
            val review = f.manager().review(many, fingerprint)
            assertEquals(600, review.moves.size)
            assertEquals(600, review.sourceHashes.size)
            assertFalse(File(f.mods, ".mod599").exists())
        } finally { f.clean() }
    }

    @Test fun largePrivilegedJournalCanRecoverAndRetainUndoAcrossRestart() {
        val f = fixture()
        try {
            val batch = (0 until 1500).map { ProfileFolderMove("mod$it", ".mod$it") }
            val paths = batch.map { it.from }.toMutableSet()
            val digest = "a".repeat(64)
            var failCommit = true
            var refuseRollback = true
            val backend = object : FolderTransactionBackend {
                override val id = "ROOT"
                override fun rootIdentity() = f.mods.canonicalPath to "fixture-root"
                override fun review(moves: List<ProfileFolderMove>, kind: BulkMoveKind): FolderPhysicalReview {
                    check(moves.all { it.from in paths && it.to !in paths })
                    return FolderPhysicalReview(f.mods.canonicalPath, "fixture-root", digest, moves.map { digest })
                }
                override fun validate(moves: List<ProfileFolderMove>, kind: BulkMoveKind) {
                    check(moves.size == batch.size && ModTreePaths.disjoint(moves.flatMap { listOf(it.from, it.to) }))
                }
                override fun commit(review: BulkFolderReview) {
                    for (move in if (failCommit) review.moves.take(750) else review.moves) {
                        check(paths.remove(move.from)); check(paths.add(move.to))
                    }
                    check(!failCommit)
                }
                override fun rollback(moves: List<ProfileFolderMove>, hashes: List<String>, kind: BulkMoveKind, rootKey: String): Boolean {
                    if (refuseRollback) return false
                    check(rootKey == "fixture-root" && hashes == moves.map { digest })
                    moves.forEach { if (paths.remove(it.to)) paths.add(it.from) }
                    return moves.all { it.from in paths && it.to !in paths }
                }
                override fun inventory() = OrganizationInventory(emptyList(), emptyList(), false, id)
            }
            val first = ModBulkTransaction(f.privateRoot, f.mods, backend)
            assertTrue(runCatching { first.applyOrganization(first.review(batch, fingerprint), fingerprint) }.isFailure)
            assertTrue(first.hasPendingRecovery())
            assertEquals(750, paths.count { it.startsWith(".") })
            refuseRollback = false
            failCommit = false
            val fresh = ModBulkTransaction(f.privateRoot, f.mods, backend)
            assertTrue(fresh.recoverOrganization())
            assertEquals(batch.map { it.from }.toSet(), paths)
            assertEquals(batch.size, fresh.applyOrganization(fresh.review(batch, fingerprint), fingerprint))
            val inverse = ModBulkTransaction(f.privateRoot, f.mods, backend)
            val undo = inverse.reviewUndo(fingerprint)
            assertEquals(batch.size, undo.moves.size)
            assertEquals(batch.size, inverse.applyOrganization(undo, fingerprint))
            assertEquals(batch.map { it.from }.toSet(), paths)
        } finally { f.clean() }
    }

    @Test fun processDeathAfterJournalAndAfterEachRenameRestoresExactBytes() {
        for (completed in 0..2) {
            val f = fixture()
            try {
                f.folder("alpha"); f.folder(".beta")
                val a = f.bytes("alpha"); val b = f.bytes(".beta")
                val tx = f.manager()
                tx.prepare(tx.review(moves, fingerprint))
                for (move in moves.take(completed)) {
                    assertTrue(File(f.mods, move.from).renameTo(File(f.mods, move.to)))
                }
                assertTrue(f.manager().recover())
                assertBytes(a, f.bytes("alpha")); assertBytes(b, f.bytes(".beta"))
                assertFalse(File(f.mods, ".alpha").exists())
                assertFalse(File(f.mods, "beta").exists())
                assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
                assertTrue(f.manager().recover())
            } finally { f.clean() }
        }
    }

    @Test fun collisionAfterPartialMoveRetainsJournalAndNeverClaimsSuccess() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager()
            tx.prepare(tx.review(moves, fingerprint))
            assertTrue(File(f.mods, "alpha").renameTo(File(f.mods, ".alpha")))
            f.folder("alpha", "unexpected")
            assertFalse(f.manager().recover())
            assertTrue(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
            assertTrue(File(f.mods, ".beta").exists())
            assertTrue(runCatching { f.manager().review(moves, fingerprint) }.isFailure)
        } finally { f.clean() }
    }

    @Test fun modifiedMovedFolderStopsRecoveryAndPreservesJournal() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager()
            tx.prepare(tx.review(moves, fingerprint))
            assertTrue(File(f.mods, "alpha").renameTo(File(f.mods, ".alpha")))
            File(f.mods, ".alpha/manifest.json").writeText("tampered")
            assertFalse(f.manager().recover())
            assertTrue(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
            assertFalse(File(f.mods, "alpha").exists())
        } finally { f.clean() }
    }

    @Test fun symlinkChildAndNestedSymlinkAreRejected() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val outside = File(f.root, "outside").also { it.writeText("private") }
            Files.createSymbolicLink(File(f.mods, "alpha/nested/link").toPath(), outside.toPath())
            assertTrue(runCatching { f.manager().review(moves, fingerprint) }.isFailure)
            Files.delete(File(f.mods, "alpha/nested/link").toPath())
            Files.createSymbolicLink(File(f.mods, ".alpha").toPath(), outside.toPath())
            assertTrue(runCatching { f.manager().review(moves, fingerprint) }.isFailure)
        } finally { f.clean() }
    }

    @Test fun rootSymlinkAndHardlinkRejectWithoutMutation() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val alias = File(f.root, "ModsAlias")
            Files.createSymbolicLink(alias.toPath(), f.mods.toPath())
            assertTrue(runCatching { ModBulkTransaction(f.privateRoot, alias).review(moves, fingerprint) }.isFailure)
            val file = File(f.mods, "alpha/manifest.json")
            val hardlink = File(f.mods, "alpha/manifest-copy.json")
            val linked = runCatching { Files.createLink(hardlink.toPath(), file.toPath()); true }.getOrElse { false }
            if (linked && runCatching { Files.getAttribute(file.toPath(), "unix:nlink") }.isSuccess) {
                assertTrue(runCatching { f.manager().review(moves, fingerprint) }.isFailure)
            }
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
        } finally { f.clean() }
    }

    @Test fun fileRenameAndDeletionBetweenReviewAndApplyAreRefused() {
        val f = fixture()
        try {
            f.folder("alpha"); f.folder(".beta")
            val tx = f.manager(); val review = tx.review(moves, fingerprint)
            File(f.mods, "alpha/manifest.json").delete()
            assertTrue(runCatching { tx.apply(review, fingerprint) }.isFailure)
            assertFalse(File(f.privateRoot, "m25-bulk-transaction.properties").exists())
        } finally { f.clean() }
    }
    @Test fun nestedBulkReviewAndApplyPreserveCategory() {
        val f = fixture()
        try {
            val folder = File(f.mods, "Category/Packs").apply { mkdirs() }
            f.folder("Category/Packs/alpha")
            val bytes = f.bytes("Category/Packs/alpha")
            val tx = f.manager()
            val review = tx.review(listOf(ProfileFolderMove("Category/Packs/alpha", "Category/Packs/.alpha")), fingerprint)
            assertEquals(1, tx.apply(review, fingerprint))
            assertTrue(folder.isDirectory)
            assertBytes(bytes, f.bytes("Category/Packs/.alpha"))
        } finally { f.clean() }
    }

    @Test fun organizationMovesDisabledModAndRetainsUndoAcrossRestart() {
        val f = fixture()
        try {
            File(f.mods, "Old").mkdir(); File(f.mods, "New").mkdir()
            f.folder("Old/.alpha")
            val bytes = f.bytes("Old/.alpha")
            val tx = f.manager()
            val preview = tx.review(listOf(ProfileFolderMove("Old/.alpha", "New/.alpha")),
                fingerprint, BulkMoveKind.RELOCATE)
            assertEquals(1, tx.applyOrganization(preview, fingerprint))
            assertBytes(bytes, f.bytes("New/.alpha"))
            assertTrue(File(f.mods, "Old").isDirectory)
            val reopened = f.manager()
            assertTrue(reopened.hasUndo())
            assertEquals(1, reopened.applyOrganization(reopened.reviewUndo(fingerprint), fingerprint))
            assertBytes(bytes, f.bytes("Old/.alpha"))
            assertFalse(File(f.mods, "New/.alpha").exists())
        } finally { f.clean() }
    }

    @Test fun categoryRenamePreservesNestedContentAndEmptyFolders() {
        val f = fixture()
        try {
            File(f.mods, "Old/Empty").mkdirs(); f.folder("Old/alpha")
            File(f.mods, "Old/notes.txt").writeText("keep")
            val before = f.bytes("Old/alpha")
            val tx = f.manager()
            val preview = tx.review(listOf(ProfileFolderMove("Old", "New")), fingerprint,
                BulkMoveKind.CATEGORY_RENAME)
            assertEquals(1, tx.applyOrganization(preview, fingerprint))
            assertTrue(File(f.mods, "New/Empty").isDirectory)
            assertEquals("keep", File(f.mods, "New/notes.txt").readText())
            assertBytes(before, f.bytes("New/alpha"))
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("New", "")),
                fingerprint, BulkMoveKind.CATEGORY_REMOVE) }.isFailure)
        } finally { f.clean() }
    }

    @Test fun createAndRemoveEmptyCategoryHaveReviewedInverse() {
        val f = fixture()
        try {
            val tx = f.manager()
            val create = tx.review(listOf(ProfileFolderMove("", "Category")), fingerprint,
                BulkMoveKind.CATEGORY_CREATE)
            tx.applyOrganization(create, fingerprint)
            assertTrue(File(f.mods, "Category").isDirectory)
            tx.applyOrganization(tx.reviewUndo(fingerprint), fingerprint)
            assertFalse(File(f.mods, "Category").exists())
            tx.applyOrganization(tx.reviewUndo(fingerprint), fingerprint)
            assertTrue(File(f.mods, "Category").isDirectory)
        } finally { f.clean() }
    }

    @Test fun productionRecoveryRequiresExplicitStoppedGamePath() {
        val f = fixture()
        try {
            File(f.mods, "New").mkdir()
            f.folder("alpha"); f.folder("beta")
            val a = f.bytes("alpha"); val b = f.bytes("beta")
            val tx = f.manager()
            val preview = tx.review(listOf(ProfileFolderMove("alpha", "New/alpha"),
                ProfileFolderMove("beta", "New/beta")), fingerprint, BulkMoveKind.RELOCATE)
            tx.prepare(preview)
            Files.move(File(f.mods, "alpha").toPath(), File(f.mods, "New/alpha").toPath())
            val reopened = f.manager()
            assertFalse(reopened.recover())
            assertTrue(reopened.hasInterruptedOrganization())
            assertTrue(reopened.recoverOrganization())
            assertBytes(a, f.bytes("alpha")); assertBytes(b, f.bytes("beta"))
            assertFalse(reopened.hasUndo())
        } finally { f.clean() }
    }

    @Test fun undoRefusesEditedDestinationAndCategoryCollision() {
        val f = fixture()
        try {
            File(f.mods, "New").mkdir(); f.folder("alpha")
            val tx = f.manager()
            val move = tx.review(listOf(ProfileFolderMove("alpha", "New/alpha")), fingerprint,
                BulkMoveKind.RELOCATE)
            tx.applyOrganization(move, fingerprint)
            File(f.mods, "New/alpha/nested/config.json").writeText("changed")
            assertTrue(runCatching { f.manager().reviewUndo(fingerprint) }.isFailure)
            assertEquals("changed", File(f.mods, "New/alpha/nested/config.json").readText())
            assertTrue(runCatching { tx.review(listOf(ProfileFolderMove("", "New")), fingerprint,
                BulkMoveKind.CATEGORY_CREATE) }.isFailure)
        } finally { f.clean() }
    }
    @Test fun undoCannotDisableProviderNeededByNewConsumer() {
        fun mod(id: String, dependencies: List<com.sdvsync.mods.models.ModDependency> = emptyList()) =
            com.sdvsync.mods.models.InstalledMod(
                com.sdvsync.mods.models.ModManifest(id, "Fixture", "1.0.0", id, "", dependencies = dependencies),
                id, "", true)
        val provider = mod("Provider")
        val consumer = mod("Consumer", listOf(com.sdvsync.mods.models.ModDependency("Provider")))
        val inverse = listOf(ProfileFolderMove("Provider", ".Provider"))
        ModOrganization.validateUndo(BulkMoveKind.TOGGLE, inverse, listOf(provider))
        assertTrue(runCatching { ModOrganization.validateUndo(BulkMoveKind.TOGGLE, inverse,
            listOf(provider, consumer)) }.isFailure)
    }

    @Test fun stoppedGameAcknowledgementDoesNotOverrideRunningObservation() {
        for (observation in GameSessionObservation.values()) {
            assertFalse(ModOrganization.permitsReviewedWrite(false, observation))
            assertEquals(observation != GameSessionObservation.RUNNING,
                ModOrganization.permitsReviewedWrite(true, observation))
        }
    }
}

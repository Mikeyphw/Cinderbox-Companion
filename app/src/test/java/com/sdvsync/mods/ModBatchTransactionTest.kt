package com.sdvsync.mods

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ModBatchTransactionTest {
    private data class Fixture(val root: File, val mods: File, val privateDir: File,
                               val incoming: File, val tx: ModBatchTransaction) {
        fun entries(): List<BatchModEntry> = listOf(
            BatchModEntry("alpha", File(incoming, "alpha")),
            BatchModEntry("beta", File(incoming, "beta")),
            BatchModEntry("gamma", File(incoming, "gamma"))
        )
        fun newTransaction() = ModBatchTransaction(privateDir, mods)
        fun journal() = File(privateDir, "m9-mod-batch.properties")
        fun original(name: String) = File(mods, "$name/old.txt").readText()
    }
    private fun fixture(): Fixture {
        val root = Files.createTempDirectory("m9-batch-test-").toFile()
        val mods = File(root, "Mods").also { check(it.mkdir()) }
        val privateDir = File(root, "private").also { check(it.mkdir()) }
        val incoming = File(root, "download").also { check(it.mkdir()) }
        for (name in listOf("alpha", "beta")) {
            val folder = File(mods, name).also { check(it.mkdir()) }
            File(folder, "old.txt").writeText("old-$name")
            File(folder, "config.json").writeText("settings-$name")
        }
        for (name in listOf("alpha", "beta", "gamma")) {
            val folder = File(incoming, name).also { check(it.mkdir()) }
            File(folder, "manifest.json").writeText("{\"Name\":\"$name\"}")
            File(folder, "new.txt").writeText("new-$name")
        }
        return Fixture(root, mods, privateDir, incoming, ModBatchTransaction(privateDir, mods))
    }
    @Test fun successfulBatchCommitsAllWithoutJournal() {
        val f = fixture()
        try {
            val backedUp = mutableListOf<String>()
            assertEquals(3, f.tx.install(f.entries(), snapshot = { backedUp += it.name }))
            assertEquals(listOf("alpha", "beta"), backedUp)
            for (name in listOf("alpha", "beta", "gamma")) {
                assertEquals("new-$name", File(f.mods, "$name/new.txt").readText())
            }
            assertEquals("settings-alpha", File(f.mods, "alpha/config.json").readText())
            assertEquals("settings-beta", File(f.mods, "beta/config.json").readText())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun exceptionDuringSecondModRollsBackAll() {
        val f = fixture()
        try {
            assertTrue(runCatching {
                f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 1) error("simulated failure") })
            }.isFailure)
            assertEquals("old-alpha", f.original("alpha"))
            assertEquals("old-beta", f.original("beta"))
            assertFalse(File(f.mods, "gamma").exists())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun processDeathAfterFirstModRecoversAll() {
        val f = fixture()
        try {
            assertTrue(runCatching {
                f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 0) throw AssertionError("kill") })
            }.isFailure)
            assertTrue(f.journal().exists())
            assertTrue(f.newTransaction().recover())
            assertEquals("old-alpha", f.original("alpha"))
            assertEquals("old-beta", f.original("beta"))
            assertFalse(File(f.mods, "gamma").exists())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun processDeathAfterAllRenamesStillRecoversOriginals() {
        val f = fixture()
        try {
            assertTrue(runCatching {
                f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 2) throw AssertionError("kill") })
            }.isFailure)
            assertTrue(f.newTransaction().recover())
            assertEquals("old-alpha", f.original("alpha"))
            assertEquals("old-beta", f.original("beta"))
            assertFalse(File(f.mods, "gamma").exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun collisionAfterDeathBlocksWholeRecovery() {
        val f = fixture()
        try {
            runCatching { f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 0) throw AssertionError() }) }
            File(f.mods, "gamma").also { check(it.mkdir()); File(it, "outside.txt").writeText("unrelated") }
            assertFalse(f.newTransaction().recover())
            assertTrue(f.journal().exists())
            assertEquals("new-alpha", File(f.mods, "alpha/new.txt").readText())
            assertEquals("unrelated", File(f.mods, "gamma/outside.txt").readText())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun editedPublishedModBlocksRecoveryWithoutDeleting() {
        val f = fixture()
        try {
            runCatching { f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 0) throw AssertionError() }) }
            File(f.mods, "alpha/user-config.json").writeText("my settings")
            assertFalse(f.newTransaction().recover())
            assertTrue(f.journal().exists())
            assertTrue(File(f.mods, "alpha/user-config.json").exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun symlinkAfterCrashBlocksRecovery() {
        val f = fixture()
        try {
            runCatching { f.tx.install(f.entries(), snapshot = {}, afterStep = { if (it == 0) throw AssertionError() }) }
            Files.createSymbolicLink(File(f.mods, "gamma").toPath(), File(f.mods, "alpha").toPath())
            assertFalse(f.newTransaction().recover())
            assertTrue(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun invalidInputsFailBeforeTouchingExistingMods() {
        val f = fixture()
        try {
            val bad = listOf(
                listOf(BatchModEntry("../outside", File(f.incoming, "alpha"))),
                listOf(BatchModEntry("alpha", File(f.incoming, "alpha")),
                    BatchModEntry("alpha", File(f.incoming, "beta"))),
                listOf(BatchModEntry(".m9-batch-trap", File(f.incoming, "alpha")))
            )
            for (plan in bad) assertTrue(runCatching { f.tx.install(plan, snapshot = {}) }.isFailure)
            assertEquals("old-alpha", f.original("alpha"))
            assertEquals("old-beta", f.original("beta"))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun staleApprovalRejectsBatchBeforeModification() {
        val f = fixture()
        try {
            val expected = f.tx.destinationFingerprint(listOf("alpha", "beta", "gamma"))
            File(f.mods, "alpha/old.txt").writeText("changed")
            assertTrue(runCatching {
                f.tx.install(f.entries(), snapshot = {}, expectedExistingDigest = expected)
            }.isFailure)
            assertEquals("changed", f.original("alpha"))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun fingerprintRejectsChangedContentsEvenWithSameFileCount() {
        val f = fixture()
        try {
            val before = f.tx.destinationFingerprint(listOf("alpha", "beta", "gamma"))
            File(f.mods, "alpha/old.txt").writeText("different-value")
            assertNotEquals(before, f.tx.destinationFingerprint(listOf("alpha", "beta", "gamma")))
            assertEquals(f.tx.destinationFingerprint(listOf("alpha", "beta", "gamma")),
                f.tx.destinationFingerprint(listOf("gamma", "beta", "alpha")))
        } finally { f.root.deleteRecursively() }
    }
    @Test fun nestedMergeAndCleanReplacePreserveCategory() {
        val f = fixture()
        try {
            val category = File(f.mods, "Content/Packs").apply { mkdirs() }
            assertTrue(File(f.mods, "alpha").renameTo(File(category, "alpha")))
            val target = File(category, "alpha")
            val source = File(f.incoming, "alpha")
            File(source, "old.txt").writeText("updated")
            File(target, "stale.txt").writeText("stale")
            val merge = BatchModEntry("Content/Packs/alpha", source, ModReplacementMode.MERGE_FILES)
            assertEquals(1, f.tx.install(listOf(merge), snapshot = {}))
            assertEquals("updated", File(target, "old.txt").readText())
            assertEquals("stale", File(target, "stale.txt").readText())
            assertEquals("settings-alpha", File(target, "config.json").readText())
            assertEquals(1, f.newTransaction().install(listOf(merge.copy(mode = ModReplacementMode.CLEAN_REPLACE)), snapshot = {}))
            assertFalse(File(target, "stale.txt").exists())
            assertTrue(category.isDirectory)
            assertTrue(File(f.mods, "beta").isDirectory)
        } finally { f.root.deleteRecursively() }
    }

    @Test fun nestedMergeCrashRollsBackBytes() {
        val f = fixture()
        try {
            val category = File(f.mods, "Content/Packs").apply { mkdirs() }
            val target = File(category, "alpha")
            assertTrue(File(f.mods, "alpha").renameTo(target))
            val entry = BatchModEntry("Content/Packs/alpha", File(f.incoming, "alpha"), ModReplacementMode.MERGE_FILES)
            assertTrue(runCatching { f.tx.install(listOf(entry), snapshot = {}, afterStep = { throw AssertionError("process death") }) }.isFailure)
            assertTrue(f.newTransaction().recover())
            assertEquals("old-alpha", File(target, "old.txt").readText())
            assertFalse(File(target, "new.txt").exists())
            assertTrue(category.isDirectory)
        } finally { f.root.deleteRecursively() }
    }
    /** Loopback models provider identity only; never invokes real root or Binder. */
    private class Loopback(private val physical: BatchPhysicalBackend, override val id: String) :
        BatchPhysicalBackend by physical {
        var available = true
        override fun rootIdentity(): BatchRoot {
            check(available) { "Provider disconnected" }
            return physical.rootIdentity()
        }
        override fun reviewIdentity(): BatchRoot = rootIdentity()
    }

    @Test fun providerPinnedRecoveryRejectsDirectAndWrongProvider() {
        val f = fixture()
        try {
            val physical = DirectBatchPhysicalBackend(f.mods)
            val root = Loopback(physical, "ROOT")
            val tx = ModBatchTransaction(f.privateDir, f.mods, root)
            val review = tx.storageBinding()
            assertTrue(runCatching { tx.install(f.entries(), snapshot = {},
                afterStep = { if (it == 0) throw AssertionError("process death") },
                expectedStorageBinding = review) }.isFailure)
            assertTrue(f.journal().exists())
            assertFalse(f.newTransaction().recover())
            val shizuku = ModBatchTransaction(f.privateDir, f.mods, Loopback(physical, "SHIZUKU"))
            assertFalse(shizuku.recover())
            root.available = false
            assertFalse(tx.recover())
            assertTrue(f.journal().exists())
            assertEquals("new-alpha", File(f.mods, "alpha/new.txt").readText())
            root.available = true
            assertTrue(tx.recover())
            assertEquals("old-alpha", f.original("alpha"))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun providerApprovalCannotBeReusedByAnotherProvider() {
        val f = fixture()
        try {
            val physical = DirectBatchPhysicalBackend(f.mods)
            val root = ModBatchTransaction(f.privateDir, f.mods, Loopback(physical, "ROOT"))
            val binding = root.storageBinding()
            val direct = f.newTransaction()
            assertNotEquals(binding, direct.storageBinding())
            assertTrue(runCatching { direct.install(f.entries(), snapshot = {},
                expectedStorageBinding = binding) }.isFailure)
            assertEquals("old-alpha", f.original("alpha"))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun rootReplacementRefusesRecoveryEvenWithIdenticalBytes() {
        val f = fixture()
        try {
            runCatching { f.tx.install(f.entries(), snapshot = {}, afterStep = { throw AssertionError() }) }
            assertTrue(f.journal().isFile)
            val oldRoot = File(f.root, "old-mods")
            assertTrue(f.mods.renameTo(oldRoot))
            assertTrue(oldRoot.copyRecursively(f.mods))
            assertFalse(f.newTransaction().recover())
            assertTrue(f.journal().isFile)
            assertEquals("new-alpha", File(f.mods, "alpha/new.txt").readText())
            assertEquals("new-alpha", File(oldRoot, "alpha/new.txt").readText())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun legacyJournalStillRecoversOnlyByDirectProvider() {
        val f = fixture()
        try {
            runCatching { f.tx.install(f.entries(), snapshot = {}, afterStep = { throw AssertionError() }) }
            val props = java.util.Properties().apply { f.journal().inputStream().use { load(it) } }
            props.setProperty("schema", "1")
            props.remove("provider"); props.remove("root_key")
            f.journal().outputStream().use { props.store(it, "legacy fixture") }
            val remote = ModBatchTransaction(f.privateDir, f.mods, Loopback(DirectBatchPhysicalBackend(f.mods), "ROOT"))
            assertFalse(remote.recover())
            assertTrue(f.newTransaction().recover())
            assertEquals("old-alpha", f.original("alpha"))
        } finally { f.root.deleteRecursively() }
    }

    @Test fun retainedSnapshotUsesRelativeIdentityAndVerifiesExportedBytes() {
        val f = fixture()
        try {
            val export = File(f.root, "exported").apply { mkdir() }
            File(export, "manifest.json").writeText("{}")
            File(export, "config.json").writeText("original")
            val physical = DirectBatchPhysicalBackend(f.mods)
            val source = BatchSnapshotSource("Category/alpha", export, physical.treeHash(export))
            val safety = ModSafety(f.privateDir, f.mods)
            val receipt = safety.snapshot(source)
            assertEquals("Category/alpha", receipt.folder)
            assertEquals("original", File(f.privateDir, "mod-snapshots/${receipt.id}/files/config.json").readText())
            File(export, "config.json").writeText("changed")
            assertTrue(runCatching { safety.snapshot(source) }.isFailure)
            assertEquals(1, safety.list().size)
        } finally { f.root.deleteRecursively() }
    }
    @Test fun replacedRootInvalidatesUnusedApproval() {
        val f = fixture()
        try {
            val binding = f.tx.storageBinding()
            val original = File(f.root, "original-mods")
            assertTrue(f.mods.renameTo(original))
            assertTrue(original.copyRecursively(f.mods))
            assertTrue(runCatching { f.tx.install(f.entries(), snapshot = {},
                expectedStorageBinding = binding) }.isFailure)
            assertFalse(f.journal().exists())
            assertEquals("old-alpha", f.original("alpha"))
        } finally { f.root.deleteRecursively() }
    }

    @Test fun confirmedAbsentDirectRootMayBeCreatedForFirstInstall() {
        val f = fixture()
        try {
            assertTrue(f.mods.deleteRecursively())
            val binding = f.tx.storageBinding()
            val entries = listOf(f.entries().last())
            val digest = f.tx.destinationFingerprint(entries.map { it.targetName })
            assertEquals(1, f.tx.install(entries, snapshot = { fail("No original exists") },
                expectedExistingDigest = digest, expectedStorageBinding = binding))
            assertEquals("new-gamma", File(f.mods, "gamma/new.txt").readText())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun reviewedPrivilegedRemovalRetainsSnapshotAndLeavesOtherMod() {
        val f = fixture()
        try {
            File(f.mods, "alpha/manifest.json").writeText("{}")
            val tx = ModBatchTransaction(f.privateDir, f.mods, Loopback(DirectBatchPhysicalBackend(f.mods), "ROOT"))
            val safety = ModSafety(f.privateDir, f.mods)
            val digest = tx.destinationFingerprint(listOf("alpha"))
            assertEquals(1, tx.remove("alpha", { safety.snapshot(it) }, digest, tx.storageBinding()))
            assertFalse(File(f.mods, "alpha").exists())
            assertEquals("old-beta", f.original("beta"))
            val snapshot = safety.list().single()
            assertEquals("alpha", snapshot.folder)
            assertEquals("old-alpha", File(f.privateDir, "mod-snapshots/${snapshot.id}/files/old.txt").readText())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun removalSnapshotFailureAndStaleReviewLeaveOriginalUntouched() {
        val f = fixture()
        try {
            File(f.mods, "alpha/manifest.json").writeText("{}")
            val tx = f.tx
            val digest = tx.destinationFingerprint(listOf("alpha"))
            val binding = tx.storageBinding()
            assertTrue(runCatching { tx.remove("alpha", { error("disk full") }, digest, binding) }.isFailure)
            assertEquals("old-alpha", f.original("alpha"))
            File(f.mods, "alpha/config.json").writeText("edited")
            assertTrue(runCatching { tx.remove("alpha", { fail("stale review must not snapshot") }, digest, binding) }.isFailure)
            assertEquals("edited", File(f.mods, "alpha/config.json").readText())
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun removedModRecoversAfterDeathOnlyThroughOriginalProvider() {
        val f = fixture()
        try {
            File(f.mods, "alpha/manifest.json").writeText("{}")
            val remote = Loopback(DirectBatchPhysicalBackend(f.mods), "SHIZUKU")
            val tx = ModBatchTransaction(f.privateDir, f.mods, remote)
            val safety = ModSafety(f.privateDir, f.mods)
            assertTrue(runCatching { tx.remove("alpha", { safety.snapshot(it) },
                tx.destinationFingerprint(listOf("alpha")), tx.storageBinding(), afterStep = { throw AssertionError("death") }) }.isFailure)
            assertFalse(File(f.mods, "alpha").exists())
            assertTrue(f.journal().exists())
            assertFalse(f.tx.recover())
            remote.available = false
            assertFalse(tx.recover())
            remote.available = true
            assertTrue(tx.recover())
            assertEquals("old-alpha", f.original("alpha"))
            assertEquals(1, safety.list().size)
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun removalRecoveryRefusesNewOccupantWithoutDeletingIt() {
        val f = fixture()
        try {
            File(f.mods, "alpha/manifest.json").writeText("{}")
            val tx = f.tx
            runCatching { tx.remove("alpha", {}, tx.destinationFingerprint(listOf("alpha")),
                tx.storageBinding(), afterStep = { throw AssertionError("death") }) }
            File(f.mods, "alpha").mkdir()
            File(f.mods, "alpha/unrelated.txt").writeText("new occupant")
            assertFalse(tx.recover())
            assertTrue(f.journal().exists())
            assertEquals("new occupant", File(f.mods, "alpha/unrelated.txt").readText())
        } finally { f.root.deleteRecursively() }
    }
    @Test fun exactRestoreReplacesConfigAndRetainsOriginal() {
        val f = fixture()
        try {
            val physical = DirectBatchPhysicalBackend(f.mods)
            val tx = ModBatchTransaction(f.privateDir, f.mods, Loopback(physical, "ROOT"))
            val source = File(f.incoming, "alpha")
            File(source, "config.json").writeText("retained-config")
            val hash = physical.treeHash(source)
            val digest = tx.destinationFingerprint(listOf("alpha"))
            val saved = mutableListOf<String>()
            assertEquals(1, tx.install(listOf(BatchModEntry("alpha", source, exactSourceHash = hash)),
                snapshot = { saved += File(it.files, "config.json").readText() },
                expectedExistingDigest = digest, expectedStorageBinding = tx.storageBinding()))
            assertEquals(listOf("settings-alpha"), saved)
            assertEquals("retained-config", File(f.mods, "alpha/config.json").readText())
            assertEquals(hash, physical.treeHash(File(f.mods, "alpha")))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun staleExactRestoreSourceAndDestinationRefuseWithoutMutation() {
        val f = fixture()
        try {
            val physical = DirectBatchPhysicalBackend(f.mods)
            val source = File(f.incoming, "alpha")
            val hash = physical.treeHash(source)
            val digest = f.tx.destinationFingerprint(listOf("alpha"))
            File(source, "new.txt").writeText("changed")
            assertTrue(runCatching {
                f.tx.install(listOf(BatchModEntry("alpha", source, exactSourceHash = hash)),
                    snapshot = {}, expectedExistingDigest = digest, expectedStorageBinding = f.tx.storageBinding())
            }.isFailure)
            assertEquals("old-alpha", f.original("alpha"))
            File(f.mods, "alpha/old.txt").writeText("external")
            assertTrue(runCatching {
                f.tx.install(listOf(BatchModEntry("alpha", source, exactSourceHash = physical.treeHash(source))),
                    snapshot = {}, expectedExistingDigest = digest, expectedStorageBinding = f.tx.storageBinding())
            }.isFailure)
            assertEquals("external", f.original("alpha"))
            assertFalse(f.journal().exists())
        } finally { f.root.deleteRecursively() }
    }

    @Test fun exportSnapshotRejectsChangedReviewedBytes() {
        val f = fixture()
        try {
            val physical = DirectBatchPhysicalBackend(f.mods)
            File(f.mods, "alpha/manifest.json").writeText("{}")
            val digest = physical.destinationFingerprint(listOf("alpha"))
            physical.exportSnapshot("alpha", digest) { source ->
                assertEquals("settings-alpha", File(source.files, "config.json").readText())
                assertEquals(physical.treeHash(source.files), source.expectedHash)
            }
            File(f.mods, "alpha/config.json").writeText("changed")
            assertTrue(runCatching { physical.exportSnapshot("alpha", digest) { error("must refuse") } }.isFailure)
        } finally { f.root.deleteRecursively() }
    }

}

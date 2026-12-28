"""Provider-bound removal source contracts; behavioral cases are in Kotlin JVM tests."""
from pathlib import Path
import unittest
BASE = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/sdvsync'
def read(path): return (BASE / path).read_text()
class RemovalContracts(unittest.TestCase):
    def test_review_binds_provider_root_and_tree_and_requires_stopped(self):
        manager = read('mods/ModFileManager.kt')
        self.assertIn('previewRemoval(review.folder, review.uniqueId) == review', manager)
        self.assertIn('archiveBackend(review.provider)', manager)
        self.assertIn('review.existingDigest, review.storageBinding', manager)
        self.assertIn('check(stopped)', manager)
        screen = read('ui/screens/InstalledModDetailScreen.kt')
        self.assertIn('enabled = stopped && !state.removalBusy', screen)
        self.assertIn('viewModel.confirmRemove(stopped)', screen)
    def test_snapshot_precedes_journal_and_hold_is_recoverable(self):
        tx = read('mods/ModBatchTransaction.kt')
        self.assertIn('snapshot(BatchSnapshotSource(name, target, old))', tx)
        self.assertIn('State.HELD, State.REMOVED -> if (!held.renameTo(target))', tx)
        self.assertIn('if (!plan.steps[i].removal) check(stageFolder(workspace, i).renameTo(target))', tx)
        self.assertLess(tx.index('journalPublished = true'), tx.index('backend.commit(plan, afterStep)'))
        self.assertIn('State.REMOVAL_READY', tx)
    def test_only_fixed_root_worker_removes_reviewed_mod(self):
        worker = read('fileaccess/PrivilegedArchiveWorker.kt')
        self.assertIn('"prepare-remove" -> PrivilegedModFolderWorker.withMutationLock(root)', worker)
        self.assertIn('val target = ModTreePaths.resolve(root, name)', worker)
        self.assertIn('modNodes(target)', worker)
        self.assertIn('engine.prepareRemoval(id, name', worker)
        backend = read('fileaccess/PrivilegedArchiveBackend.kt')
        self.assertIn('request("prepare-remove"', backend)
        self.assertIn('step.removal && step.hadOriginal', backend)
        self.assertIn('snapshot(BatchSnapshotSource(name, export, step.oldHash))', backend)

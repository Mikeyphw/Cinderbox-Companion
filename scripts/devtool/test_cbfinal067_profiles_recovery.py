"""Combined FINAL06/07 source boundaries; native tests cover exact bytes."""
from pathlib import Path
import subprocess
import sys
import unittest
ROOT = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/sdvsync'

class CombinedProfileStorageContract(unittest.TestCase):
    def read(self, p):
        return (ROOT / p).read_text()
    def test_profile_review_and_recovery_are_provider_bound(self):
        s = self.read('mods/ModFileManager.kt')
        for token in ('profile-folder-transactions', 'profileFolderJournal.pendingProvider()',
                      'profileFolderEngine(provider).first.recoverOrganization()',
                      'profileFolderJournal.undoProvider()', 'physicalWitness(physical) == plan.filesystemWitness',
                      'review.undoReceiptDigest', 'applyOrganization(physical, fresh.preview.fingerprint)'):
            self.assertIn(token, s)
        self.assertNotIn('fun applyProfileSafely(', s)
    def test_manual_backup_and_restore_use_verified_exact_preimage(self):
        s = self.read('mods/ModFileManager.kt')
        for token in ('previewRemoval(review.folder, review.uniqueId) == review',
                      'previewSnapshotRestore(review.snapshotId) == review',
                      'exactSourceHash = review.sourceHash', 'expectedStorageBinding = review.storageBinding',
                      'backend.exportSnapshot(review.folder, review.existingDigest)',
                      'profileConfigs.retainBeforeRestore(review, original)'):
            self.assertIn(token, s)
        wire = self.read('fileaccess/PrivilegedArchiveWorker.kt')
        for token in ('"prepare-restore"', '"export-snapshot"', '"read-config"', 'ArchiveWire.readRoot(input) == identity'):
            self.assertIn(token, wire)
        vm = self.read('ui/viewmodels/ModManagerViewModel.kt')
        self.assertIn('fileManager.restoreReviewedSnapshot(review, stopped)', vm)
        self.assertNotIn('fileManager.restoreSnapshot(id)', vm)
    def test_game_write_probe_explicit_and_not_authorization(self):
        panel = self.read('ui/components/LocalFolderAccessPanel.kt')
        self.assertIn('Test direct write access', panel)
        self.assertIn('ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION', panel)
        self.assertIn('deployment checks still required', panel)
        policy = self.read('local/CinderboxDownloadDestination.kt')
        method = policy.split('fun checkDirectWriteAccess()', 1)[1].split('fun requireWritableForInstall', 1)[0]
        self.assertIn('LocalFolderReadPolicy.state(target)', method)
        self.assertIn('StoragePreflight.check(target)', method)
        self.assertNotIn('RootShell', method)
        self.assertIn('StoragePreflight.requireWritable(selected)', policy)

    def test_shizuku_qualification_source_gate_chain(self):
        # Match the hosted R2F source-contract step; unittest discovery alone
        # otherwise misses these standalone scripts.
        repo = Path(__file__).resolve().parents[2]
        for gate in ('m25_r2f_shizuku_gate', 'm25_bulk_r2e_gate',
                     'm25_bulk_r2d_shizuku_gate', 'm25_bulk_r2d_gate',
                     'm25_bulk_r2c_gate', 'm25_bulk_r2b_gate',
                     'm25_bulk_gate', 'm25_group_gate', 'r47_gate', 'r48_gate'):
            with self.subTest(gate=gate):
                run = subprocess.run([sys.executable, '-B', str(repo / 'scripts/devtool' / (gate + '.py'))],
                                     cwd=repo, capture_output=True, text=True, timeout=120)
                self.assertEqual(run.returncode, 0, run.stdout + run.stderr)

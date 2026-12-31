"""Source regressions for M5. Independent of Gradle; CI also runs JVM tests."""
from pathlib import Path
import unittest
from ci_workflow_contract import effective_ci_source
ROOT=Path(__file__).resolve().parents[2]

def read(p):return effective_ci_source(ROOT,p)

class M5SafeOperationsTest(unittest.TestCase):
    def test_import_requires_preview(self):
        m=read('app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt')
        self.assertIn('pending.enqueue(normalized.archive,',m)
        self.assertIn('fun confirmPendingReview(',m)
        self.assertIn('fileManager.installFromZip(archive, prior.approvalKey, prior.replacementMode, prior.category, approvedProvider = prior.storageProvider, stopped = stopped)',m)
        self.assertIn('fun discardPendingReview(',m)
        self.assertNotIn('fileManager.installFromZip(tempFile)',m)
    def test_review_commit_does_not_suspend_under_queue_lock(self):
        m=read('app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt')
        confirm=m.split('fun confirmPendingReview(',1)[1].split('fun discardPendingReview(',1)[0]
        locked, outside=confirm.split('when (installedResult)',1)
        self.assertIn('val installedResult = pending.withReceipt(reviewReceipt)',locked)
        self.assertIn('fileManager.installFromZip(archive, prior.approvalKey, prior.replacementMode, prior.category, approvedProvider = prior.storageProvider, stopped = stopped)',locked)
        self.assertIn('update(reviewReceipt.jobId, "INSTALLED"',locked)
        self.assertLess(locked.index('update(reviewReceipt.jobId, "INSTALLED"'),locked.index('pending.clear()'))
        self.assertNotIn('dataStore.setModMetadata',locked)
        self.assertIn('dataStore.setModMetadata',outside)
        self.assertIn('reviewReceipt.source',outside)
        self.assertIn('Install succeeded, metadata update failed',outside)
    def test_remote_download_preserves_review_or_guarded_auto_install(self):
        service=read('app/src/main/java/com/sdvsync/mods/ModDownloadService.kt')
        self.assertIn('ModReviewQueue(filesDir).enqueue(', service)
        self.assertIn('ModDownloadPreferences.requiresApproval(this)', service)
        self.assertIn('ModDownloadState.REVIEW_REQUIRED', service)
        self.assertIn('fileManager.installRequestedArchive(tmp,', service)
        manager=read('app/src/main/java/com/sdvsync/mods/ModFileManager.kt')
        auto=manager.split('internal fun installRequestedArchive',1)[1].split('private fun extractZip',1)[0]
        self.assertEqual(auto.count('prepareArchivePlan('), 1)
        self.assertLess(auto.index('prepareArchivePlan('), auto.index('commitArchivePlan('))
        self.assertIn('updates.verify(plan.inventory', auto)
        self.assertIn('beforeCommit()', auto)
    def test_fail_closed_legacy_mod_install(self):
        src=read('app/src/main/java/com/sdvsync/mods/ModFileManager.kt')
        self.assertIn('fun installFromZip(zipFile: File): InstallResult = InstallResult.Error',src)
        self.assertIn('currentReview.approvalKey == approvedReviewKey',src)
        self.assertIn('plan.transaction.install(entries, snapshot =',src)
        self.assertIn('safety.snapshot(target)',src)
        batch=read('app/src/main/java/com/sdvsync/mods/ModBatchTransaction.kt')
        for term in ('m9-mod-batch.properties', 'fun recover(): Boolean',
                     'internal fun treeHash(', 'snapshot(BatchSnapshotSource(entry.targetName, existing, originalHash))', 'journal.delete()',
                     'originalFolder(workspace, i)', 'states[i]'):
            self.assertIn(term,batch)
    def test_mod_removal_is_snapshot_backed(self):
        src=read('app/src/main/java/com/sdvsync/mods/ModFileManager.kt')
        self.assertIn('safety.snapshot(folder)',src)
        self.assertIn('safety.begin(folderName, snapshot, "remove")',src)
        self.assertIn('fun restoreSnapshot(id: String)',src)
    def test_visible_review_and_restore_controls(self):
        ui=read('app/src/main/java/com/sdvsync/ui/screens/ModManagerScreen.kt')
        dialog=read('app/src/main/java/com/sdvsync/ui/screens/ModArchiveReviewDialog.kt')
        self.assertIn('ModArchiveReviewDialog(',ui)
        self.assertIn('cbreview.install',dialog)
        self.assertIn('Discard archive',dialog)
        self.assertIn('Retained mod snapshots',ui)
        self.assertIn('viewModel.restoreRetainedSnapshot(snapshot.id)',ui)
        self.assertIn('prior ?: fileManager.previewSnapshotRestore(id)',read('app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt'))
    def test_operations_and_journal_are_app_private(self):
        safety=read('app/src/main/java/com/sdvsync/mods/ModSafety.kt')
        self.assertIn('mod-operation.properties',safety)
        self.assertIn('mod-snapshots',safety)
        self.assertIn('private val modsDir: File',safety)
        self.assertIn('fun recover(): Boolean',safety)
    def test_recovery_never_acknowledges_an_unbacked_journal(self):
        src=read('app/src/main/java/com/sdvsync/mods/ModSafety.kt')
        self.assertIn('if (list().none { it.id == id && it.folder == name }) return false', src)
        self.assertNotIn('return if (data.getProperty("operation") == "install")', src)
        self.assertIn('An initial install has no prior snapshot', src)
    def test_ci_enforces_m5(self):
        for p in ('.github/workflows/build.yml','.github/workflows/devtool-android-build.yml'):
            self.assertIn("test_m5_*.py",read(p))

if __name__=='__main__':unittest.main()

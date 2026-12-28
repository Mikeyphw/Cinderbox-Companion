"""Static integration contracts; native JVM tests exercise transaction behavior."""
from pathlib import Path
import unittest

BASE = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/sdvsync/mods'

class ArchiveBackendContracts(unittest.TestCase):
    def test_private_journal_provider_and_root_binding(self):
        s = (BASE / 'ModBatchTransaction.kt').read_text()
        self.assertIn('interface BatchPhysicalBackend', s)
        self.assertIn('setProperty("provider", backend.id)', s)
        self.assertIn('props.getProperty("root_key") != root.key', s)
        self.assertIn('schema == "1" && backend.id != "DIRECT"', s)
        self.assertIn('props.getProperty("provider") != backend.id', s)
        self.assertLess(s.index('journalPublished = true'), s.index('backend.commit(plan, afterStep)'))
        self.assertIn('backend.rollback(plan)', s)
        self.assertIn('Batch content changed before commit', s)
        self.assertIn('Batch postimage could not be verified', s)

    def test_approval_and_verified_snapshot_binding(self):
        manager = (BASE / 'ModFileManager.kt').read_text()
        safety = (BASE / 'ModSafety.kt').read_text()
        self.assertIn('expectedStorageBinding = currentReview.storageBinding', manager)
        self.assertIn('transaction.storageBinding() == storageBinding', manager)
        self.assertIn(':storage:$storageBinding', safety)
        self.assertIn('treeHash(data) == expectedHash', safety)
        self.assertIn('retainSnapshot(source.name, source.files, source.expectedHash)', safety)
        self.assertIn('ModBatchTransaction(context.filesDir, modsDir)', manager)
        self.assertIn('PrivilegedArchiveBackend(context, requiredProvider)', manager)
        self.assertIn('plan.backend.id == "DIRECT" || stopped', manager)

if __name__ == '__main__': unittest.main()

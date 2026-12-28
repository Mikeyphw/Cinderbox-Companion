"""Source checks for the provider-pinned shared organization transaction lane."""
from pathlib import Path
import unittest

BASE = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class PrivilegedTransactions(unittest.TestCase):
    def test_shared_physical_engine_and_private_journal(self):
        engine = (BASE / "mods/ModBulkTransaction.kt").read_text()
        worker = (BASE / "fileaccess/PrivilegedModFolderWorker.kt").read_text()
        self.assertIn('setProperty("provider", backend.id)', engine)
        self.assertIn('props.getProperty("provider") != backend.id', engine)
        self.assertIn('if (backend == null) physicalCommit(review) else backend.commit(review)', engine)
        self.assertIn('worker', worker)
        self.assertIn('engine.physicalCommit(', worker)
        self.assertIn('engine.physicalRollback(', worker)
        self.assertNotIn('engine.applyOrganization(', worker)
        self.assertIn('val held = channel.tryLock()', worker)
        self.assertIn('requireGameNotRunning()', worker)

    def test_root_transport_and_shizuku_are_not_generic_writers(self):
        backend = (BASE / "fileaccess/PrivilegedFolderBackend.kt").read_text()
        worker = (BASE / "fileaccess/PrivilegedModFolderWorker.kt").read_text()
        self.assertIn('detector.isRootExplicitlyEnabled()', backend)
        self.assertIn('ShizukuFileAccess.localReadService()', backend)
        self.assertIn('check(id in candidates(context))', backend)
        self.assertIn('PrivilegedLocalRead.target("MODS", "")', worker)
        self.assertIn('RootShell.quote(apk)', backend)
        self.assertNotIn('deleteRecursively', worker)
        self.assertNotIn('writeFileChunk', worker)

if __name__ == '__main__':
    unittest.main()

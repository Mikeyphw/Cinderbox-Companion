from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'app/src/main/java/com/sdvsync'

class PrivilegedArchiveTransport(unittest.TestCase):
    def test_fixed_transport_and_scope(self):
        client = (BASE / 'fileaccess/PrivilegedArchiveBackend.kt').read_text()
        worker = (BASE / 'fileaccess/PrivilegedArchiveWorker.kt').read_text()
        service = (BASE / 'fileaccess/FileService.kt').read_text()
        aidl = (ROOT / 'app/src/main/aidl/com/sdvsync/fileaccess/IFileService.aidl').read_text()
        self.assertIn('transactModArchive(in ParcelFileDescriptor request, in ParcelFileDescriptor response)', aidl)
        self.assertIn('service.transactModArchive(incoming, outgoing)', client)
        self.assertIn('RootModArchiveProcess', client)
        self.assertIn('redirectInput(request)', client)
        self.assertIn('PrivilegedLocalRead.target("MODS", "")', worker)
        self.assertIn('!BuildConfig.CBNX_LAB', worker)
        self.assertIn('PrivilegedArchiveWorker.execute(input, output)', service)
        self.assertIn('PrivilegedModFolderWorker.withMutationLock(root)', worker)
        self.assertIn('PrivilegedModFolderWorker.requireGameNotRunning()', worker)
        self.assertIn('require(plan.root == identity)', worker)
        self.assertIn('matches.size == 1', worker)
        self.assertIn('snapshot(BatchSnapshotSource(step.name, files, step.oldHash))', client)

    def test_protocol_bounds_and_no_automatic_privileged_install(self):
        wire = (BASE / 'fileaccess/ArchiveWire.kt').read_text()
        manager = (BASE / 'mods/ModFileManager.kt').read_text()
        dialog = (BASE / 'ui/screens/ModArchiveReviewDialog.kt').read_text()
        service = (BASE / 'mods/ModDownloadService.kt').read_text()
        self.assertIn('CREATE_NEW, WRITE, NOFOLLOW_LINKS', wire)
        self.assertIn('ModTreePaths.valid(it)', wire)
        self.assertIn('name.substringBeforeLast', wire)
        self.assertIn('length in 0..maxEntry', wire)
        self.assertIn('batchTransactions.pendingProvider()', manager)
        self.assertIn('plan.backend.id == "DIRECT" || stopped', manager)
        self.assertIn('onInstall(true)', dialog)
        self.assertIn('fileManager.requireDirectMutationAllowed()', (BASE / 'ui/viewmodels/ModManagerViewModel.kt').read_text())
        self.assertIn('preview.storageProvider != "DIRECT"', (BASE / 'mods/AutomaticArchivePolicy.kt').read_text())

if __name__ == '__main__': unittest.main()

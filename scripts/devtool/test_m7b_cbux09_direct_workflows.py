"""Source-level contracts for direct app-wide actions (device qualification separate)."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class DirectWorkflows(unittest.TestCase):
    def test_conflict_choice_binds_both_copies_and_account(self):
        engine = read("sync/SyncEngine.kt")
        for token in ("captureTarget(folder)", "exactSaveFiles(folder, account)",
                      "downloadFile(file.fullPath, file)", "conflict != witness",
                      "saveFileManager.checkTarget(local)", "expectedTarget = stamps, expectedAccount = account",
                      "backupManager.backupSaveData(folder, cloudFiles)"):
            self.assertIn(token, engine)
        witness = read("sync/SyncConflictPolicy.kt")
        for token in ("field(scope)", "field(present.toString())", "field(account.toString())",
                      "digest(bytes)", "field(it.remoteIdentity)", "field(it.sha1.lowercase())"):
            self.assertIn(token, witness)
        vm = read("ui/viewmodels/SyncDetailViewModel.kt")
        self.assertIn("current.result != shown", vm)
        self.assertIn("shown.witness", vm)
        self.assertNotIn("approveSyncPreview()", vm)

    def test_import_restore_pull_share_recoverable_write(self):
        for file in ("saves/SaveBundleManager.kt", "ui/viewmodels/BackupListViewModel.kt", "sync/SyncEngine.kt"):
            self.assertIn("writeRecoverable(", read(file))
        common = read("saves/SaveFileManager.kt")
        for token in ("checkTarget(expected)", "backupManager.backupSaveData(expected.folder, expected.files)",
                      "backupManager.writeDirectSave", "SaveWritePolicy.canCompensate",
                      "SaveWritePolicy.sameFiles(after.files, expected.files + files)", "beforeMutation()"):
            self.assertIn(token, common)
        backups = read("saves/SaveBackupManager.kt")
        self.assertIn("target.readBytes().contentEquals(data)", backups)
        self.assertIn("staged.renameTo(backupDir)", backups)
        self.assertIn('!it.name.startsWith(".pending-save-")', backups)

    def test_download_discard_confirmation_is_bound_and_non_destructive(self):
        ui = read("ui/screens/GameDownloadScreen.kt")
        self.assertIn("discardInterruptedDownload(record)", ui)
        self.assertIn("Discard interrupted download record?", ui)
        self.assertIn("Game files remain", ui)
        manager = read("download/GameDownloadManager.kt")
        self.assertIn("recovery.discard(expected)", manager)
        recovery = read("download/GameDownloadRecovery.kt").split("fun discard(",1)[1]
        self.assertIn("current == expected", recovery)
        self.assertNotIn("deleteRecursively", recovery)

if __name__ == "__main__": unittest.main()

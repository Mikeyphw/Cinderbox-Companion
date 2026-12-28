"""Operation Center is a status observer with closed workflow routing."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class OperationCenter(unittest.TestCase):
    def read(self, name):
        return (ROOT / name).read_text()

    def test_global_activity_and_typed_routes(self):
        chrome = self.read("ui/components/WorkspaceChrome.kt")
        self.assertIn("cbwork07.global.activity", chrome)
        self.assertIn("onClick = onOperations", chrome)
        screen = self.read("ui/screens/OperationCenterScreen.kt")
        self.assertIn("onOpenDestination(operation.destination)", screen)
        self.assertNotIn("when (card.action)", screen)
        main = self.read("MainActivity.kt")
        self.assertIn('destination.tab.route', main)
        self.assertIn('OperationDestination.DEPENDENCIES', main)
        self.assertIn('onDependencyQueueOpened =', main)

    def test_read_only_bounded_evidence(self):
        evidence = self.read("diagnostics/OperationCenterEvidence.kt")
        for token in ("statusSnapshot()", "DependencyQueue(context).active().size",
                      "LinkOption.NOFOLLOW_LINKS", "mod-review-backlog", "m25-bulk-transaction.properties"):
            self.assertIn(token, evidence)
        for forbidden in ("ModReviewQueue(", "archiveForReview(", "inputStream(", ".recover(",
                          "scanInventory(", ".delete(", ".renameTo("):
            self.assertNotIn(forbidden, evidence)
        screen = self.read("ui/screens/OperationCenterScreen.kt")
        self.assertIn("LifecycleResumeEffect(context)", screen)
        self.assertIn("while (resumed)", screen)
        self.assertIn("withContext(Dispatchers.IO)", screen)
        self.assertNotIn("ModManagerViewModel", screen)
        self.assertNotIn("SteamAuthenticator", screen)

    def test_privacy_and_status_categories(self):
        policy = self.read("diagnostics/WorkspaceOperationsPolicy.kt")
        for status in ("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "PAUSED",
                       "VERIFY_REQUIRED", "BLOCKED", "INTERRUPTED", "FAILED", "REVIEW_REQUIRED",
                       "INSTALLED", "COMPLETED", "DISCARDED", "CANCELLED"):
            self.assertIn('"'+status+'"', policy)
        self.assertIn("mod_queue_unavailable", policy)
        self.assertIn("dependency_queue", policy)
        self.assertNotIn("ModDownloadRecord", policy)
        screen = self.read("ui/screens/OperationCenterScreen.kt")
        self.assertIn('put("privacy", "allowlisted-status-only")', screen)
        self.assertIn('put("progress_percent"', screen)
        self.assertNotIn('put("detail"', screen)
        self.assertIn("operations.filter", screen)

    def test_live_telemetry_is_scoped_and_released(self):
        for file, kinds in (("SyncDetailViewModel", ("SYNC_TRANSFER", "SYNC_PREVIEW")),
                            ("BackupListViewModel", ("SAVE_BACKUP", "SAVE_RESTORE")),
                            ("ModManagerViewModel", ("MOD_INSTALL", "MOD_BULK", "MOD_RESTORE", "MOD_PROFILE"))):
            source = self.read(f"ui/viewmodels/{file}.kt")
            for kind in kinds:
                self.assertIn(f"WorkspaceActivity.begin(WorkspaceActivityKind.{kind})", source)
            self.assertEqual(source.count("WorkspaceActivity.begin("), source.count("finally { activity.close() }"))
        tracker = self.read("diagnostics/WorkspaceActivity.kt")
        self.assertIn("AtomicBoolean(false)", tracker)
        self.assertIn("counts.update", tracker)
        self.assertIn("asStateFlow()", tracker)

if __name__ == "__main__":
    unittest.main()

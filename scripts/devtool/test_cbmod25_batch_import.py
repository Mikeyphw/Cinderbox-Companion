"""CB-MOD25 source contracts; runtime crash and ZIP cases live in Android/JVM tests."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def source(path): return (ROOT / path).read_text()

class BatchImportContracts(unittest.TestCase):
    def test_picker_and_browser_use_same_durable_worker(self):
        main = source("MainActivity.kt")
        vm = source("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("Intent.ACTION_SEND_MULTIPLE", main)
        self.assertIn("intent.clipData", main)
        self.assertIn("archiveModel.importSharedArchives(selected)", main)
        self.assertIn("durableArchiveImport(uris.distinct(), false, shared = true)", vm)
        self.assertIn("durableArchiveImport(uris.distinct(), folder)", vm)
        self.assertIn("ActivityResultContracts.OpenMultipleDocuments()", source("ui/screens/ModDownloadsScreen.kt"))

    def test_shared_sources_are_private_and_atomic(self):
        vm = source("ui/viewmodels/ModManagerViewModel.kt")
        body = vm.split("private fun durableArchiveImport(", 1)[1].split("private val batchPolicies", 1)[0]
        self.assertIn("source-$index.copy", body)
        self.assertIn("target.fd.sync()", body)
        self.assertIn("StandardCopyOption.ATOMIC_MOVE", body)
        self.assertIn("if (plan.shared)", body)
        self.assertIn("stageSource(plan.cursor)", body)
        self.assertNotIn("installFromZip(", body)

    def test_startup_resume_and_queue_backpressure(self):
        main = source("MainActivity.kt")
        vm = source("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("archiveModel.recoverImportOnStartup()", main)
        self.assertIn("archiveModel.recoverImportWhenQueueHasRoom()", main)
        self.assertIn("importJournal.setWaitingForQueue(true)", vm)
        self.assertIn("!importJournal.isPaused()", vm)

    def test_admission_replay_and_duplicate_receipts(self):
        vm = source("ui/viewmodels/ModManagerViewModel.kt")
        queue = source("mods/ModSafety.kt")
        self.assertIn("if (!admitted)", vm)
        self.assertIn("pending.importWasDuplicate(plan.jobId)", vm)
        self.assertIn("existingLocalReceipts.firstOrNull { it.sha256 == digestHex }", queue)
        self.assertIn("markImportAdmission(importKey, duplicate = true)", queue)
        self.assertIn("finishClear()", queue)

    def test_dedup_checks_all_payload_bytes_and_limits_nested_archives(self):
        norm = source("mods/BatchArchiveImport.kt")
        for contract in ("previousPayloads", "hash.update(buffer, 0, n)", "seenPayloads.add(fingerprint)",
                         "depth <= 4 && index < 500", "roots.none { file.toPath().startsWith(it.toPath()) }"):
            self.assertIn(contract, norm)

    def test_review_is_saved_but_not_automatic_install_authority(self):
        vm = source("ui/viewmodels/ModManagerViewModel.kt")
        queue = source("mods/ModSafety.kt")
        self.assertIn("pending.saveLocalDecision(receipt, selected, review.category)", vm)
        self.assertIn("require(expected.importKey == null && expected.batchManaged", queue)
        self.assertIn("install_preimage", queue)
        self.assertIn("recoverLocalInstall(receipt, review.approvalKey)", vm)

    def test_dependency_check_repeated_before_transaction(self):
        fm = source("mods/ModFileManager.kt")
        install = fm.split("fun installFromZip(zipFile: File, approvedReviewKey:", 1)[1].split("private fun commitArchivePlan", 1)[0]
        self.assertLess(install.index("check(currentReview.dependencyBlock == null)"), install.index("beforeCommit()"))
        self.assertLess(install.index("beforeCommit()"), install.index("commitArchivePlan(plan, stopped)"))
        self.assertIn("RequiredDependencyGraph(projected)", source("mods/ImportDependencyPolicy.kt"))

if __name__ == "__main__":
    unittest.main()

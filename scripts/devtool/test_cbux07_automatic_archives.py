from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class AutomaticArchives(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_one_plan_and_exact_guards(self):
        fm = self.read("mods/ModFileManager.kt")
        auto = fm.split("internal fun installRequestedArchive(", 1)[1].split("private fun extractZip(", 1)[0]
        self.assertEqual(1, auto.count("prepareArchivePlan("))
        for gate in ("preview.sha256 == expectedDigest", "workspaceDeploymentScope() == expectedScope",
                     "updates.withRequestedBinding(", "dependencies.withExactBinding(",
                     "AutomaticArchivePolicy.check(", "updates.verify(", "beforeCommit()"):
            self.assertLess(auto.index(gate), auto.index("commitArchivePlan("))
        commit = fm.split("private fun commitArchivePlan(", 1)[1].split("internal fun installRequestedArchive(", 1)[0]
        for gate in ("plan.transaction.install", "safety.snapshot(target)",
                     "expectedExistingDigest = currentReview.existingDigest",
                     "expectedStorageBinding = currentReview.storageBinding"):
            self.assertIn(gate, commit)

    def test_queue_authority_is_consumed_before_writes_and_never_inferred(self):
        queue = self.read("mods/ModSafety.kt")
        vm = self.read("ui/viewmodels/ModManagerViewModel.kt")
        resume = vm.split("private suspend fun resumeRequestedArchive(", 1)[1].split("fun chooseReplacementMode", 1)[0]
        self.assertIn("pending.automaticReceipts()", resume)
        self.assertIn("pending.withAutomaticReceipt(receipt)", resume)
        self.assertIn("pending.disableAuto(receipt)", resume)
        self.assertLess(resume.index("pending.disableAuto(receipt)"), resume.index("journal.beginRequestedInstall(receipt)"))
        self.assertIn("journal.update(receipt.jobId, \"VERIFY_REQUIRED\"", resume)
        self.assertIn("expected.copy(autoScope = null, explicitInstall = false)", queue)
        self.assertIn("it.autoScope != null && it.queueId != null && it.batchManaged != true", queue)
        self.assertIn("it.name.startsWith(\"item-\")", queue)
        self.assertIn("ATOMIC_MOVE", queue)

    def test_no_new_download_or_privileged_confirmation_bypass(self):
        service = self.read("mods/ModDownloadService.kt")
        policy = self.read("mods/AutomaticArchivePolicy.kt")
        self.assertIn("item.forceReview || ModDownloadPreferences.requiresApproval(this)", service)
        self.assertIn('preview.storageProvider != "DIRECT"', policy)
        self.assertIn("graph.dependentClosure", policy)
        self.assertIn("graph.prerequisiteClosure", policy)
        self.assertIn("dependency.matches(preview.manifests)", policy)
        self.assertIn("previousDependencies", policy)
        self.assertNotIn("NexusBrowserLauncher", policy)
        self.assertNotIn("NexusModSource", policy)

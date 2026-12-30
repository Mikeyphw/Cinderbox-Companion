"""CB-UX01 source contract: command authorization, private validation, deletion only."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class DirectActionPolicy(unittest.TestCase):
    def test_profile_command_retains_cached_membership_journal(self):
        controls = read("ui/screens/LocalProfileControls.kt")
        self.assertIn("model.selectWorkspaceProfile(profile, onApplied)", controls)
        self.assertIn("model.changeWorkspaceMembership(request.ids, request.enable", controls)
        self.assertNotIn("LoadoutReviewDialog", controls)
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        command = vm.split("fun selectWorkspaceProfile(", 1)[1].split("suspend fun previewWorkspaceMembership", 1)[0]
        self.assertIn("stageWorkspaceGesture(profile.id, emptyMap(), onComplete)", command)
        worker = vm.split("private fun startDeploymentWorker", 1)[1].split("suspend fun applyWorkspaceProfile", 1)[0]
        self.assertLess(worker.index("previewWorkspaceDeployment"), worker.index("applyWorkspaceProfile(review, stopped = true)"))
        self.assertIn("dataStore.beginWorkspaceProfileTransition", vm)
        self.assertIn("dataStore.reconcileWorkspaceProfileTransition(actual, review.deployment?.scope)", vm)

    def test_archive_command_bound_to_exact_receipt_and_validated(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        prep = vm.split("private fun prepareReview(", 1)[1].split("fun importFromUri", 1)[0]
        self.assertIn("receipt == expectedReceipt", prep)
        self.assertIn("ready.matchesReceipt(it)", prep)
        self.assertIn("if (ready.canInstallReviewed) confirmPendingReview", prep)
        execute = vm.split("fun confirmPendingReview(", 1)[1].split("fun discardPendingReview", 1)[0]
        for guard in ("fileManager.requireDirectMutationAllowed()", "pending.withReceipt(reviewReceipt)",
                      "reviewedState.matchesReceipt(reviewReceipt)", "prior.approvalKey", "updateStore.withVerified("):
            self.assertIn(guard, execute)
        ui = read("ui/screens/ModDownloadsScreen.kt")
        self.assertIn("reviewModel.installPendingArchive(reviewHead)", ui)
        self.assertIn('Text("Resolve archive issue")', ui)
        self.assertNotIn("I fully closed", read("ui/screens/ModArchiveReviewDialog.kt"))

    def test_backup_direct_removal_confirmed_and_bound_to_identity(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        body = vm.split("fun reviewLocalModAction(", 1)[1].split("fun refreshRetainedSnapshots", 1)[0]
        self.assertIn("if (backup) executeLocalModAction", body)
        self.assertIn("action.busy || action.backup", body)
        self.assertIn("fileManager.previewRemoval(action.mod.folderName, action.mod.manifest.uniqueID)", body)
        self.assertIn("check(review.version == action.mod.manifest.version)", body)
        self.assertIn("fileManager.removeReviewed(review, true)", body)
        local = read("ui/screens/LocalModInlineRow.kt").split("fun LocalModActionDialog(", 1)[1]
        self.assertIn("if (action.backup || action.busy) return", local)
        self.assertEqual(1, local.count("AlertDialog("))
        self.assertNotIn("Checkbox", local)
        manager = read("mods/ModFileManager.kt")
        self.assertIn("installation.observeGameSession(context) != GameSessionObservation.RUNNING", manager)
        self.assertIn("previewRemoval(review.folder, review.uniqueId) == review", manager)

    def test_sync_validation_and_snapshot_recovery_not_removed(self):
        sync = read("ui/viewmodels/SyncDetailViewModel.kt")
        self.assertIn("engine.executeRequestedSync(folder, direction", sync)
        self.assertIn("shown.witness", sync)
        engine = read("sync/SyncEngine.kt")
        self.assertIn("conflict != witness", engine)
        self.assertIn("saveFileManager.writeRecoverable", engine)
        self.assertNotIn("Approve reviewed sync", read("ui/screens/SyncDetailScreen.kt"))
        mod = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("prior ?: fileManager.previewSnapshotRestore(id)", mod)
        self.assertIn("fileManager.restoreReviewedSnapshot(review, stopped)", mod)

    def test_delete_folder_only_after_confirm(self):
        ui = read("ui/screens/ModOrganizationDialog.kt")
        self.assertIn("onClick = { deleteCategory = category }", ui)
        self.assertIn("deleteCategory?.let { path ->", ui)
        self.assertIn("OrganizationAction.REMOVE_EMPTY_CATEGORY, sourceCategory = path", ui)
        self.assertNotIn("StoppedGameConfirmation", ui)
        self.assertNotIn("Review folder changes", ui)
if __name__ == "__main__": unittest.main()

"""Native workspace operations must reuse review guards, not direct file writes."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class NativeLocalMods(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_local_selection_uses_shared_projection_and_review(self):
        s = self.read("ui/screens/MyModsScreen.kt")
        for marker in ("val installedMods = state.folderProjection.visibleMods", "items(state.folderProjection.rows, key = { localFolderRowKey(it,",
                       "LocalSelectionBar(state, viewModel", "viewModel.openPendingReview()",
                       "ModOrganizationDialog(viewModel, organizationSelection, organizationCategory, organizationScope, organizationWitness)", "viewModel.toggleSelectedMod("):
            self.assertIn(marker, s)
        bar = self.read("ui/screens/LocalSelectionBar.kt")
        for marker in ("model.selectVisibleMods()", "model.changeSelectedWorkspaceMembership(true", "model.changeSelectedWorkspaceMembership(false"):
            self.assertIn(marker, bar)
        for forbidden in ("installFromZip(", "applyProfile(", "toggleMod(", "deleteRecursively(", "NexusModSource"):
            self.assertNotIn(forbidden, s)

    def test_zip_stages_only_and_binds_review_to_visible_receipt(self):
        s = self.read("ui/screens/MyModsScreen.kt")
        for marker in ("ActivityResultContracts.OpenMultipleDocuments()", "viewModel.importFromUris(",
                       "matchesHead = state.pendingReceiptReady", "confirmPendingReview(state, it)",
                       "discardPendingReview(state)", "!state.isImportingArchive"):
            self.assertIn(marker, s)
        vm = self.read("ui/viewmodels/ModManagerViewModel.kt")
        body = vm.split("private fun durableArchiveImport(", 1)[1].split("private val batchPolicies", 1)[0]
        self.assertIn("pending.enqueue(archive,", body)
        self.assertIn("BatchArchiveImport.MAX_CONTAINER", body)
        self.assertIn("importJournal.checkpoint", body)
        self.assertIn("importJournal.clear(plan)", body)
        self.assertNotIn("installFromZip", body)

    def test_tools_are_embedded_with_explicit_actions(self):
        s = self.read("ui/screens/MyModsScreen.kt")
        self.assertIn("embedded = workspaceTab != null", s)
        self.assertIn("initialUniqueId = initialUpdateId", s)
        self.assertIn("initialProfileId = initialProfileId", s)
        for name in ("AdvancedUpdatesDialog", "AdvancedLoadoutsDialog", "ModHealthDialog"):
            self.assertIn("WorkspacePanelHost(embedded,", self.read("ui/screens/" + name + ".kt"))
        tools = self.read("ui/screens/WorkspaceToolsScreen.kt")
        self.assertIn("if (embedded) content()", tools)
        self.assertIn("ModHealthDialog(model, embedded = true", tools)
        self.assertIn("embedded = true, initialTab = 2", tools)
        health = self.read("ui/screens/ModHealthDialog.kt")
        self.assertIn("if (!embedded && initialTab == 0) LaunchedEffect(Unit) { model.scanModHealth() }", health)

    def test_snapshot_restore_direct_and_no_unrelated_preview(self):
        s = self.read("ui/screens/WorkspaceToolsScreen.kt")
        self.assertIn("model.restoreRetainedSnapshot(snapshot.id)", s)
        self.assertNotIn("ReviewedModSnapshotDialog(", s)
        vm = self.read("ui/viewmodels/ModManagerViewModel.kt")
        body = vm.split("fun restoreRetainedSnapshot(", 1)[1].split("fun clearImportMessage", 1)[0]
        self.assertIn("observation != GameSessionObservation.RUNNING", body)
        self.assertIn("prior ?: fileManager.previewSnapshotRestore(id)", body)
        self.assertIn("pendingPolicyReady = false", body)
        self.assertNotIn("refreshSafetyState()", body)
        self.assertIn("refreshRetainedSnapshots()", body)

    def test_profile_edits_are_atomic_exact_and_protected(self):
        store = self.read("mods/ModDataStore.kt")
        body = store.split("suspend fun editReviewedProfile(", 1)[1].split("suspend fun duplicateProfile", 1)[0]
        self.assertIn("context.modDataStore.edit", body)
        self.assertIn("profiles.singleOrNull { it.id == source.id } == source", body)
        self.assertIn("require(!source.isProtected && !ProfileWorkspacePolicy.isDefault(source))", body)
        self.assertIn("replacement.enabledModIds == source.enabledModIds", body)
        panel = self.read("ui/screens/AdvancedLoadoutsDialog.kt")
        self.assertIn("model.deleteAdvancedLoadout(profile)", panel)
        self.assertIn("model.saveAdvancedNote(profile, id, note)", panel)

if __name__ == "__main__":
    unittest.main()

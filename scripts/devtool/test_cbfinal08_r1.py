"""FINAL08-R1 source regressions; native rendering and device transactions need Android CI."""
from pathlib import Path
import unittest
BASE = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (BASE / path).read_text()

class CorrectiveLibraryContracts(unittest.TestCase):
    def test_flat_rows_and_icon_controls(self):
        ui = read("ui/screens/MyModsScreen.kt")
        row = ui.split("items(state.folderProjection.rows, key", 1)[1].split("ModsPane.UPDATES ->", 1)[0]
        for old in ("Surface(", "ModsEntry(", 'Text("Nexus")', '"Enabled" else "Disabled"'):
            self.assertNotIn(old, row)
        inline = read("ui/screens/LocalModInlineRow.kt")
        self.assertIn("LocalModInlineRow(", row)
        self.assertIn("viewModel.changeRowWorkspaceMembership", row)
        for required in ("Switch(", "Icons.Outlined.Warning", "Icons.Outlined.SystemUpdate",
                         "Icons.Outlined.Settings", "Icons.Outlined.Extension",
                         "contentDescription"):
            self.assertIn(required, inline)
        for old in ("Surface(", "StardewCard(", "BorderStroke("):
            self.assertNotIn(old, inline)
        self.assertIn('IconButton(onClick = onOpenDiscover', ui)
        self.assertIn('Icons.Outlined.FilterList', ui)
        self.assertIn('Icons.Outlined.MoreVert', ui)
        self.assertNotIn('Text(pane.label, maxLines', ui)

    def test_details_use_shared_direct_profile_membership(self):
        for screen in ("MyModsScreen.kt", "InstalledModDetailScreen.kt", "ModManagerScreen.kt"):
            ui = read("ui/screens/" + screen)
            self.assertIn("LocalProfileControls(", ui)
            self.assertIn(".changeWorkspaceMembership(" if screen == "InstalledModDetailScreen.kt" else ".changeRowWorkspaceMembership(", ui)
            self.assertNotIn("viewModel.toggleMod(", ui)
        detail = read("ui/screens/InstalledModDetailScreen.kt")
        self.assertNotIn("StardewCard", detail)
        self.assertNotIn("PixelDivider", detail)
        self.assertIn("DetailDisclosure", detail)
        self.assertIn("ModUpdateInsight.safeUpdateUrl", detail)
        self.assertIn("viewModel.confirmRemove(true)", detail)
        self.assertIn("viewModel::showBackupDialog", detail)
        vm = read("ui/viewmodels/InstalledModDetailViewModel.kt")
        self.assertIn("matches.singleOrNull()", vm)
        for vm_path in ("InstalledModDetailViewModel.kt", "ModManagerViewModel.kt"):
            implementation = read("ui/viewmodels/" + vm_path)
            self.assertNotIn("fileManager.enableMod(", implementation)
            self.assertNotIn("fileManager.disableMod(", implementation)
        controls = read("ui/screens/LocalProfileControls.kt")
        self.assertIn("model.changeWorkspaceMembership", controls)
        self.assertIn("model.selectWorkspaceProfile", controls)
        self.assertIn("busy || state.isApplyingBulkSelection || state.profileTransitionActive", controls)
        self.assertIn("manage && edit == null && deleting == null", controls)

    def test_indexed_latest_projection_and_selection_guards(self):
        policy = read("mods/ProfileWorkspacePolicy.kt")
        self.assertIn("class Index(", policy)
        self.assertIn("namesById[id.lowercase(Locale.ROOT)]", policy)
        self.assertNotIn("all.filter { candidate", policy)
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        projection = vm.split("private fun updateDisplayedMods()", 1)[1]
        self.assertIn("launch(Dispatchers.Default)", projection)
        self.assertIn("LocalModSearch.Catalog(", read("ui/viewmodels/LocalLibraryProjection.kt"))
        self.assertIn("generation != projectionGeneration.get()", projection)
        self.assertIn("projectionInputs(current) != projectionInputs(state)", projection)
        self.assertIn("current.selectedModIds.intersect(selectableIds)", projection)
        self.assertIn("projectionPending = false", projection)
        for name in ("selectVisibleMods", "changeRowSelection"):
            body = vm.split("fun " + name, 1)[1].split("\n    fun ", 1)[0]
            self.assertIn("selectionReady(old)", body)
        self.assertIn("!state.projectionPending", vm.split("private fun selectionReady", 1)[1].split("fun toggleSelectedMod", 1)[0])

if __name__ == "__main__": unittest.main()


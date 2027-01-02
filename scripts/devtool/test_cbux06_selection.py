"""Source contracts for scope-bound presentation and durable batch dispatch."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class CompactSelection(unittest.TestCase):
    def test_visibility_changes_do_not_clear_selection(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        for method in ("setFilter", "setSearchQuery", "setSearchFields", "setUpdatableOnly", "setGroupMode", "setFolderGrouping"):
            body = vm.split("fun " + method + "(", 1)[1].split("\n    fun ", 1)[0].split("\n    private fun ", 1)[0]
            self.assertNotIn("selectedModIds = emptySet()", body)
        self.assertIn("LocalSelectionIdentity.retain(it.selectedModIds, it.installedMods, mods)", vm)
        self.assertIn("LocalSelectionIdentity.retain(state.selectedModIds, state.installedMods, mods)", vm)
        self.assertIn("selectionMode = scope != null && scope == folderScope && selectionMode", vm)
        self.assertIn("LocalSelectionIdentity.merge(old.selectedModIds, visible)", vm)

    def test_shared_context_bar_is_outside_lazy_rows(self):
        for path in ("MyModsScreen", "ModManagerScreen"):
            ui = read("ui/screens/" + path + ".kt")
            self.assertLess(ui.index("LocalSelectionBar(state, viewModel"), ui.index("items(state.folderProjection.rows"))
            self.assertIn("rememberLocalLibraryScroll", ui)
            self.assertIn("viewModel.toggleLocalRowExpansion(key, presentationScope)", ui)
        bar = read("ui/screens/LocalSelectionBar.kt")
        self.assertIn("actions include them", bar)
        self.assertIn("expected.keys == selected", bar)
        for action in ("true", "false"):
            self.assertIn(f"changeSelectedWorkspaceMembership({action}, state.folderScope, expected)", bar)

    def test_batch_and_row_dispatch_check_scope_and_instance_under_lock(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        stage = vm.split("private fun stageWorkspaceGesture", 1)[1].split("fun changeWorkspaceMembership", 1)[0]
        lock = stage.index("deploymentGestures.withLock")
        self.assertLess(lock, stage.index("check(expectedScope == scope)"))
        self.assertLess(lock, stage.index("LocalSelectionIdentity.eligible(mods).entries.containsAll(expectedInstances.entries)"))
        self.assertLess(stage.index("expectedInstances.keys == requests.keys"), stage.index("dataStore.stageDeployment"))
        self.assertIn("expectedInstances = expected", vm)
        self.assertIn("expectedInstances = mapOf(id to LocalSelectionIdentity.witness(mod))", vm)
        organizer = read("ui/screens/ModOrganizationDialog.kt")
        self.assertIn("val scopeReady = initialSelectionReady", organizer)
        self.assertIn("expectedPaths = paths", organizer)

    def test_projection_and_row_gesture_separate_from_write(self):
        row = read("ui/screens/LocalModInlineRow.kt")
        body = row.split("internal fun LocalModInlineRow(", 1)[1].split("private fun InlineHeading", 1)[0]
        self.assertIn("presentation: LocalModRowPresentation", body)
        self.assertNotIn("state: ModManagerState", body)
        self.assertIn("onClick = if (selection) onSelect else onExpand", body)
        self.assertIn("onLongClick = if (presentation.selectable) onLongSelect else null", body)
        self.assertIn("val open = expanded", body)
        self.assertIn("presentation.desired", body)
        self.assertIn("contentPackHostName ?: host.uniqueID", body)
        scroll = read("ui/screens/LocalLibraryScroll.kt")
        self.assertIn("capturedRows.indexOfFirst", scroll)
        self.assertIn("withContext(Dispatchers.Default)", scroll)
        self.assertIn("scroll.isScrollInProgress", scroll)
        self.assertIn("model.saveLocalViewport(scope, surface, position)", scroll)

if __name__ == "__main__": unittest.main()

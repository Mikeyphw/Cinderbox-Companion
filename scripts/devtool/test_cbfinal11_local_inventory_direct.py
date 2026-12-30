"""Navigation cache and direct membership contracts; physical transactions retain fresh witnesses."""
from pathlib import Path
import unittest
MAIN = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/sdvsync'
def read(path): return (MAIN / path).read_text()

class LocalInventoryDirect(unittest.TestCase):
    def test_navigation_and_delta_reuse(self):
        manager = read('mods/ModFileManager.kt')
        vm = read('ui/viewmodels/ModManagerViewModel.kt')
        self.assertIn('@Volatile private var displaySnapshot', manager)
        self.assertIn('DisplaySnapshot(revision, indexed ?: it, categories)', manager)
        self.assertIn('cached.mods.filterNot', manager)
        entry = vm.split('fun setLocalInventoryVisible',1)[1].split('private fun reconcileInventoryChange',1)[0]
        self.assertNotIn('invalidateDisplayInventory', entry)
        self.assertNotIn('directModsState', entry)
        ensure = vm.split('private fun ensureLocalInventory',1)[1].split('fun loadInstalledMods',1)[0]
        self.assertIn('cachedDisplayInventory()', ensure)
        self.assertIn('applyInstalledResults(cached.mods, complete = true)', ensure)
        self.assertIn('else loadInstalledMods(forceManifestRead = false)', ensure)
        self.assertIn('fileManager.invalidateDisplayInventory()', vm)
        self.assertIn('if (newInventory) restoreCachedUpdateMetadata()', ensure)
        self.assertIn('observedRevision = fileManager.inventoryChanges.value.revision', vm.split('catch (e: Exception) {\n                AppLogger.e(TAG, "Failed to load mods"',1)[1].split('finally',1)[0])
    def test_toggle_no_dialog_but_fresh_transaction(self):
        controls = read('ui/screens/LocalProfileControls.kt')
        self.assertIn('model.changeWorkspaceMembership(request.ids, request.enable', controls)
        self.assertNotIn('model.previewWorkspaceMembership', controls)
        self.assertNotIn('LoadoutReviewDialog(', controls)
        self.assertIn('model.selectWorkspaceProfile(profile, onApplied)', controls)
        vm = read('ui/viewmodels/ModManagerViewModel.kt')
        action = vm.split('fun changeWorkspaceMembership',1)[1].split('suspend fun applyWorkspaceProfile',1)[0]
        self.assertIn('fileManager.previewWorkspaceDeployment', action)
        self.assertIn('applyWorkspaceProfile(review, stopped = true)', action)
        self.assertNotIn('loadInstalledMods()', action)
        fm = read('mods/ModFileManager.kt')
        plan = fm.split('fun previewMembership',1)[1].split('private fun commitLoadout',1)[0]
        self.assertIn('profileInventoryReview(provider, ids)', plan)
        self.assertIn('physicalProfileReview', plan)
        commit = fm.split('private fun commitLoadout',1)[1].split('fun switchReviewedLoadout',1)[0]
        self.assertIn('physicalWitness(physical) == plan.filesystemWitness', commit)
        self.assertIn('complete = true', commit)
    def test_batch_and_collapsed_metadata(self):
        ui = read('ui/screens/MyModsScreen.kt') + read('ui/screens/LocalSelectionBar.kt')
        for label in ('Select mods', 'Enable all', 'Disable all', 'Enable selected', 'Disable selected'):
            self.assertIn(label, ui)
        row = read('ui/screens/LocalModInlineRow.kt')
        for label in ('mod.manifest.author', 'mod.manifest.uniqueID', 'Content pack for', 'bodySmall'):
            self.assertIn(label, row)

if __name__ == '__main__': unittest.main()

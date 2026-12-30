"""Profile workspace source integration and recovery contract."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class ProfileWorkspace(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_shared_selection_and_recovery(self):
        store = self.read("mods/ModDataStore.kt")
        vm = self.read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn('ProfileWorkspacePolicy.defaultProfile()', store)
        self.assertIn('prefs[ACTIVE_PROFILE_KEY] = target.id', store)
        self.assertIn('require(!source.isProtected && !ProfileWorkspacePolicy.isDefault(source))', store)
        self.assertIn('dataStore.profileSelection.combine(workspaceProfileActive)', vm)
        self.assertIn('profileRecoveryPending = selected.pending && !live', vm)
        body = vm.split('suspend fun applyWorkspaceProfile(', 1)[1].split('suspend fun createWorkspaceProfile(', 1)[0]
        self.assertLess(body.index('beginWorkspaceProfileTransition'), body.index('fileManager.switchReviewedLoadout'))
        self.assertLess(body.index('check(actual == after)'), body.index('reconcileWorkspaceProfileTransition(actual, review.deployment?.scope)'))

    def test_local_actions_direct_profile_switch_reviewed(self):
        screen = self.read("ui/screens/MyModsScreen.kt")
        controls = self.read("ui/screens/LocalProfileControls.kt")
        for label in ('Enable visible mods', 'Disable visible mods', 'Enable all installed mods', 'Disable all installed mods'):
            self.assertIn(label, screen)
        self.assertIn('viewModel.changeRowWorkspaceMembership(mod, enabled, presentationScope)', screen)
        self.assertIn('model.changeWorkspaceMembership', controls)
        self.assertIn('model.selectWorkspaceProfile(profile, onApplied)', controls)
        self.assertIn('LocalProfileControls(model', self.read("ui/screens/WorkspaceToolsScreen.kt"))
        self.assertIn('onOpenNexus = onOpenNexusMod', screen)
        self.assertIn('onOpenNexus(it)', self.read('ui/screens/LocalModInlineRow.kt'))

    def test_large_profile_budget_is_end_to_end(self):
        codec = self.read("mods/profile/PortableProfileCodec.kt")
        policy = self.read("mods/AdvancedLoadoutPolicy.kt")
        store = self.read("mods/ModDataStore.kt")
        receipt = self.read("mods/ProfileSwitchReceipt.kt")
        transaction = self.read("mods/ModBulkTransaction.kt")
        worker = self.read("fileaccess/PrivilegedModFolderWorker.kt")
        backend = self.read("fileaccess/PrivilegedFolderBackend.kt")
        self.assertNotIn("MAX_MODS", codec)
        self.assertNotIn("512", policy)
        self.assertNotIn("enabled.size <=", store.split("suspend fun ensureDefaultProfile", 1)[1].split("suspend fun getProfiles", 1)[0])
        self.assertNotIn("512", receipt)
        self.assertIn("check(temp.length() in 1..maxReceiptBytes)", receipt)
        self.assertIn("MAX_STEPS = ModTreePaths.MAX_MOD_FOLDERS", transaction)
        self.assertIn("check(temp.length() in 1..MAX_JOURNAL_BYTES)", transaction)
        self.assertIn("array.length() in 1..ModTreePaths.MAX_MOD_FOLDERS", worker)
        self.assertIn("execute(readFramedRequest(input))", worker)
        self.assertIn("require(input.read() == -1)", worker)
        self.assertIn("service.transactModFoldersStream(input, output)", backend)
        self.assertNotIn("service.transactModFolders(bytes)", backend)

    def test_manifest_errors_do_not_hide_profiles(self):
        manager = self.read("mods/ModFileManager.kt")
        self.assertNotIn('rejectInvalidKnownIdentity = true', manager.split('private fun profileInventoryReview', 1)[1].split('fun observeProfileInventory', 1)[0])
        self.assertIn('mods.none { it.manifest.uniqueID.lowercase(Locale.ROOT) in invalidIds }', manager)
        self.assertIn('require(ModTreePaths.disjoint(observed.mods.map { it.folderName }))', manager)

if __name__ == '__main__':
    unittest.main()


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
        self.assertIn('dataStore.profileSelection.collect', vm)
        body = vm.split('suspend fun applyWorkspaceProfile(', 1)[1].split('suspend fun createWorkspaceProfile(', 1)[0]
        self.assertLess(body.index('beginWorkspaceProfileTransition'), body.index('fileManager.switchReviewedLoadout'))
        self.assertLess(body.index('check(actual == after)'), body.index('reconcileWorkspaceProfileTransition(actual)'))

    def test_local_actions_are_reviewed(self):
        screen = self.read("ui/screens/MyModsScreen.kt")
        controls = self.read("ui/screens/LocalProfileControls.kt")
        for label in ('Enable visible mods', 'Disable visible mods', 'Enable all installed mods', 'Disable all installed mods'):
            self.assertIn(label, screen)
        self.assertIn('ProfileMembershipRequest(setOf(id), enabled)', screen)
        self.assertIn('model.previewWorkspaceMembership', controls)
        self.assertIn('model.applyWorkspaceProfile(approved, stopped)', controls)
        self.assertIn('LocalProfileControls(model', self.read("ui/screens/WorkspaceToolsScreen.kt"))
        self.assertIn('onOpenNexusMod(nexusId)', screen)

    def test_manifest_errors_do_not_hide_profiles(self):
        manager = self.read("mods/ModFileManager.kt")
        self.assertIn('rejectInvalidKnownIdentity = true', manager)
        self.assertIn('mods.none { it.manifest.uniqueID.lowercase(Locale.ROOT) in invalidIds }', manager)
        self.assertIn('also(ModOrganization::validateInventory)', manager)

if __name__ == '__main__':
    unittest.main()

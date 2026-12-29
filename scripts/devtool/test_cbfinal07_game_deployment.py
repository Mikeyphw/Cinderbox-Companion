"""Source contracts for the cumulative unpushed FINAL07/08 deployment follow-up."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "app/src/main/java/com/sdvsync"
def read(path): return (BASE / path).read_text()

class GameDeploymentContracts(unittest.TestCase):
    def test_discover_shortcut_is_not_inventory_gated(self):
        ui = read("ui/screens/MyModsScreen.kt")
        self.assertEqual(1, ui.count('testTag("cinderbox.mods.section.discover")'))
        self.assertLess(ui.index('testTag("cinderbox.mods.section.discover")'),
                        ui.index('if (state.error == null && (!state.isLoading || state.installedMods.isNotEmpty()))'))
        self.assertIn('IconButton(onClick = onOpenDiscover', ui)

    def test_fixed_root_provider_pinning_and_lab_deny(self):
        worker = read("fileaccess/PrivilegedGameDeploymentWorker.kt")
        backend = read("fileaccess/PrivilegedGameDeploymentBackend.kt")
        recovery = read("download/GameDownloadRecovery.kt")
        self.assertIn('!BuildConfig.CBNX_LAB', worker)
        self.assertIn('PrivilegedLocalRead.target("GAME_FILES", "")', worker)
        self.assertIn('PrivilegedModFolderWorker.withMutationLock(target)', worker)
        self.assertIn('check(id in candidates(context))', backend)
        self.assertIn('service.transactGameDeployment(incoming, outgoing)', backend)
        self.assertIn('RootGameDeploymentProcess', backend)
        for forbidden in ('deleteRecursively(', 'writeFileChunk(', 'readFileChunk(', 'ProcessBuilder('):
            self.assertNotIn(forbidden, worker)
        self.assertIn('deployment_root_key', recovery)
        self.assertIn('check(current.deploymentDigest == null || current.deploymentDigest == digest)', recovery)
        self.assertIn('check(current.deploymentDigest == null)', recovery)

    def test_steam_verification_precedes_privileged_publication(self):
        service = read("download/GameDownloadService.kt")
        verify = service.split('private suspend fun verifyFiles(', 1)[1].split('private fun publishPrivileged(', 1)[0]
        self.assertLess(verify.index('M24DepotManifestCrosscheck.verify('), verify.index('publishPrivileged('))
        self.assertLess(verify.index('requireDepotManifestFingerprint('), verify.index('publishPrivileged('))
        commit = service.split('private fun publishPrivileged(', 1)[1]
        self.assertLess(commit.index('bindDeploymentDigest(digest)'), commit.index('backend.publish('))
        self.assertLess(commit.index('backend.publish('), commit.index('recordedDestination = destination'))
        self.assertLess(commit.index('recordedDestination = destination'), commit.index('completedPrivileged('))

    def test_no_live_replacement_or_partial_deletion(self):
        engine = read("fileaccess/GameDeploymentPhysical.kt")
        self.assertIn('require(identity() == key && !exists(target))', engine)
        self.assertIn('verifyOwned(staged, token, expected)', engine)
        self.assertIn('check(published(key, token, expected))', engine)
        self.assertIn('Files.move(staged.toPath(), quarantine(token).toPath())', engine)
        self.assertIn('Files.move(staged.toPath(), target.toPath())', engine)
        self.assertNotIn('deleteRecursively(', engine)
        self.assertNotIn('REPLACE_EXISTING', engine)
        self.assertIn('const val LIVE_UPDATES_ENABLED: Boolean = false', read("download/R43BUpdateCoordinator.kt"))

if __name__ == "__main__": unittest.main()

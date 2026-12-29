"""Source contracts for FINAL10: navigation, flat chrome and unchanged write authority."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class Final10Contracts(unittest.TestCase):
    def test_game_overview_uses_real_status_and_no_decorative_cover(self):
        game = read("ui/screens/ApprovedGameScreen.kt")
        self.assertNotIn("GameLandscape", game)
        self.assertNotIn("Surface(", game)
        self.assertIn("R43DDestinationPresentation.from(", game)
        self.assertIn("LocalFolderAccessPanel(", game)
        self.assertIn("compact = true", game)
        self.assertIn("if (isSteamConnected) onOpenGameSetup else onConnectSteam", game)
        for unsafe in ("startDownload(", "startProtectedUpdateConfirmed(", "requestShizukuPermission("):
            self.assertNotIn(unsafe, game)

    def test_settings_actions_route_to_focused_existing_destinations(self):
        main = read("MainActivity.kt")
        self.assertIn('onOpenNexus = { parentNavController.navigate("mods_browse") }', main)
        self.assertIn('onOpenAccount = { navigateToPrimaryTab(WorkspaceTab.ACCOUNT.route) }', main)
        for area in ("STORAGE", "SAVES", "MODS", "APP"):
            self.assertIn(f'set("cbfinal10.settings.area", "{area}")', main)
        settings = read("ui/screens/SettingsScreen.kt")
        for area in ("STORAGE", "SAVES", "MODS", "APP"):
            self.assertIn(f"area == SettingsArea.ALL || area == SettingsArea.{area}", settings)
        self.assertIn("confirmRoot = true", settings)
        self.assertIn('viewModel.setFileAccessMode("Root")', settings)
        self.assertIn("PasswordVisualTransformation()", settings)
        self.assertIn("confirmLogout = true", settings)
        self.assertIn("if (count < state.maxBackups) confirmRetention = count", settings)
        self.assertIn("Apply and prune", settings)
        self.assertNotIn("PixelDivider()", settings)

    def test_local_status_does_not_fetch_release_metadata(self):
        vm = read("ui/viewmodels/SettingsViewModel.kt")
        self.assertIn("fun loadLocal() = loadStatus(includeReleaseMetadata = false)", vm)
        self.assertLess(vm.index("if (!includeReleaseMetadata) return@launch"), vm.index("releaseChecker.getLatestRelease("))
        self.assertIn("viewModel.loadLocal()", read("ui/screens/ApprovedMoreScreen.kt"))
        self.assertIn("settingsViewModel.loadLocal()", read("ui/screens/ApprovedDeepStatusScreen.kt"))

    def test_save_navigation_and_explicit_cloud_review(self):
        screen = read("ui/screens/ApprovedSavesScreen.kt")
        self.assertIn("items(visible, key = { it.folderName })", screen)
        self.assertIn("No matching saves", screen)
        self.assertIn("state.cloudInventoryKnown && state.localInventoryKnown", screen)
        self.assertIn('testTag("cinderbox.saves.cloud-tab")', screen)
        self.assertNotIn("Surface(", screen)
        detail = read("ui/screens/ApprovedSaveDeepScreen.kt")
        self.assertIn("refreshWorkspaceSaves(includeCloud = false, selected = saveFolderName)", detail)
        self.assertIn("onCheckCloud = { cloudRequested = true; dashboardViewModel.refreshWorkspaceSaves(includeCloud = true, selected = saveFolderName) }", detail)
        self.assertIn("dashboard.localInventoryKnown && dashboard.cloudInventoryKnown && !dashboard.isLoading", detail)

    def test_restore_exact_snapshot_and_stopped_guards_remain(self):
        native = read("ui/screens/WorkspaceSteamScreens.kt")
        self.assertIn("confirmationSave == name", native)
        self.assertIn("detail.backups.any { it.backupDir == restore }", native)
        self.assertIn("stopped && mayWrite && confirmationMatches", native)
        self.assertIn("model.restoreBackup(restore, stopped)", native)
        legacy = read("ui/screens/BackupListScreen.kt")
        self.assertIn("state.saveFolderName == saveFolderName", legacy)
        self.assertIn("viewModel.restoreBackup(backupDir, stopped)", legacy)

    def test_setup_actual_actions_still_explicit(self):
        setup = read("ui/screens/GameDownloadScreen.kt")
        for confirm in ("startProtectedUpdateConfirmed()", "rollbackProtectedUpdateConfirmed()", "recoverProtectedUpdateConfirmed()"):
            self.assertIn(confirm, setup)
        self.assertIn("DeveloperFeaturePolicy.canChooseAlternativeDownloadPath", setup)
        self.assertIn("viewModel.onDownloadButtonClicked()", setup)
        self.assertNotIn("PixelProgressBar(", setup)
        self.assertNotIn("StardewCard {", setup)

if __name__ == "__main__": unittest.main()

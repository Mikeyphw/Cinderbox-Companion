"""Native Steam workspace observation and explicit reviewed operations."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class SteamSavesWorkspace(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_independent_workspace_routes_and_optional_login(self):
        main = self.read("MainActivity.kt")
        for key in ("workspace-saves-local", "workspace-saves-cloud", "workspace-save-backups",
                    "WorkspaceSaveBackupsScreen(", "WorkspaceSteamAccountScreen(", "workspaceMode = true"):
            self.assertIn(key, main)
        self.assertIn("if (activeTab == WorkspaceTab.CLOUD || activeTab == WorkspaceTab.ACCOUNT) steamAuthenticator.activateWorkspace()", main)
        self.assertNotIn("if (activeTab?.workspace == Workspace.STEAM) steamAuthenticator.activateWorkspace()", main)

    def test_native_local_and_cloud_observations_are_separate(self):
        vm = self.read("ui/viewmodels/DashboardViewModel.kt")
        body = vm.split("fun refreshWorkspaceSaves(", 1)[1].split("    init {", 1)[0]
        for token in ("if (includeCloud && clientManager.isLoggedIn && account != 0L)",
                      "selected == name && includeCloud && name in cloud",
                      "includeMetadata = !includeCloud || selected != null",
                      "cloudInventoryKnown = cloudKnown", "localInventoryKnown = localAttempt.isSuccess",
                      "account != sessionStore.steamId", "workspaceGeneration != generation"):
            self.assertIn(token, body)
        self.assertNotIn("loginWithSavedSession", body)
        self.assertIn('else if (workspaceMode == null && legacyRequested) refresh()', vm)
        self.assertNotIn("writeLocalSave", body)
        ui = self.read("ui/screens/ApprovedSavesScreen.kt")
        self.assertIn("if (cloudSelected) viewModel.validateCloudObservation()", ui)
        self.assertIn("else viewModel.refreshWorkspaceSaves(includeCloud = false)", ui)
        self.assertIn("syncReady = workspaceTab == null || (cloudSelected && state.cloudInventoryKnown && state.localInventoryKnown)", ui)

    def test_local_observation_preserves_metadata_failures_and_unknown_state(self):
        src = self.read("saves/SaveFileManager.kt")
        body = src.split("suspend fun observeWorkspaceSaves(", 1)[1].split("suspend fun readLocalSave", 1)[0]
        self.assertIn("checkNotNull(fileAccess.listDirectories", body)
        self.assertIn("associateWith", body)
        self.assertIn("catch (_: Exception) { null }", body)
        self.assertNotIn("writeFile", body)
        self.assertNotIn("mkdirs", body)
        detail = self.read("ui/screens/ApprovedSaveDeepScreen.kt")
        self.assertIn("refreshWorkspaceSaves(includeCloud = true, selected = saveFolderName)", detail)
        self.assertIn("syncReviewReady = dashboard.localInventoryKnown && dashboard.cloudInventoryKnown", detail)

    def test_backup_index_no_writes_and_restore_existing_guards(self):
        manager = self.read("saves/SaveBackupManager.kt").split("fun listRetainedSaveGroups", 1)[1].split("internal fun writeDirectSave", 1)[0]
        self.assertIn("!Files.isSymbolicLink", manager)
        self.assertIn("listBackups(it.name).size", manager)
        for forbidden in ("mkdirs()", "deleteRecursively(", "backupSaveData("):
            self.assertNotIn(forbidden, manager)
        vm = self.read("ui/viewmodels/BackupListViewModel.kt")
        for marker in ("requireStopped()", "observation != GameSessionObservation.RUNNING",
                       "backupManager.backupSaveData(saveFolderName, current.files)", "saveFileManager.writeRecoverable(target, backupFiles, backupManager)",
                       "backupManager.listBackups(saveFolderName)", "saveFileManager.checkTarget(current)",
                       "loadGeneration.get()"):
            self.assertIn(marker, vm)
        ui = self.read("ui/screens/WorkspaceSteamScreens.kt")
        self.assertIn("enabled = mayBackup", ui)
        self.assertIn("val mayBackup = mayWrite && group?.localPresent == true", ui)
        self.assertIn("model.restoreBackup(backup.backupDir)", ui)
        self.assertIn("index.localKnown && group != null", ui)

    def test_account_uses_explicit_auth_and_never_displays_tokens(self):
        src = self.read("ui/screens/WorkspaceSteamScreens.kt").split("fun WorkspaceSteamAccountScreen",1)[1]
        self.assertIn("authenticator.logout()", src)
        self.assertNotIn("confirmLogout = true", src)
        self.assertIn("session.username", src)
        self.assertIn("session.hasSession()", src)
        for forbidden in ("accessToken", "refreshToken", "loginWithSavedSession", "startDownload", "writeLocalSave"):
            self.assertNotIn(forbidden, src)

if __name__ == "__main__":
    unittest.main()

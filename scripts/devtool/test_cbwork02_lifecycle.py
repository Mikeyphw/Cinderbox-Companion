"""Source regression contracts for the workspace cache and lazy activation."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class WorkspaceLifecycle(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_workplace_models_share_only_the_main_owner(self):
        activity = self.read("MainActivity.kt")
        main = activity.split("fun MainScreen(", 1)[1]
        self.assertEqual(main.count('key = "workspace-local"'), 3)
        self.assertEqual(main.count('key = "workspace-discover-${tab.name}"'), 1)
        self.assertIn('key = "workspace-discover-COLLECTIONS"', main)
        self.assertIn('composable("main") { entry ->\n            MainScreen(parentNavController = navController, workspaceOwner = entry)', activity)
        self.assertIn("workspaceOwner: NavBackStackEntry", main)
        self.assertNotIn('getBackStackEntry("main")', main)
        self.assertEqual(main.count("viewModelStoreOwner = workspaceOwner"), 8)
        self.assertIn('startDestination = startupRoute', main)
        self.assertNotIn("LaunchedEffect(Unit) { updateViewModel.checkForUpdate() }", main)

    def test_initializing_local_model_does_not_prepare_archive(self):
        model = self.read("ui/viewmodels/ModManagerViewModel.kt")
        init = model.split("    init {", 1)[1].split("private val _health", 1)[0]
        self.assertNotIn("refreshSafetyState()", init)
        self.assertIn("reconcileInventoryChange(change)", init)
        self.assertIn("change.revision == inventoryRevision + 1", model)
        self.assertIn("inventoryRevision != fileManager.inventoryChanges.value.revision", model)
        self.assertIn("reconcileInventoryChange(fileManager.inventoryChanges.value)", model)
        manager = self.read("mods/ModFileManager.kt")
        self.assertIn("publishInventoryChange(installed.takeIf { it.size == entries.size }, provider = plan.backend.id)", manager)
        self.assertIn("publishInventoryChange()", manager)

    def test_saved_tab_has_no_implicit_catalog_or_badge_scan(self):
        discover = self.read("ui/screens/ApprovedModsScreen.kt")
        lifecycle = discover.split("LifecycleResumeEffect(browseViewModel)", 1)[1].split("val ctx", 1)[0]
        self.assertIn("workspaceTab != WorkspaceTab.SAVED", lifecycle)
        self.assertNotIn("refreshInstalledSourceIds()", lifecycle)
        browse = self.read("ui/viewmodels/ModBrowseViewModel.kt")
        self.assertIn("catalogVisible && (!catalogRequested || keyChanged)", browse)
        self.assertIn('savedState["catalogQuery"] = query', browse)
        self.assertIn("installedBadgeJob?.cancel()", browse)

    def test_cold_steam_recovery_requires_activation_or_previous_login(self):
        auth = self.read("steam/SteamAuthenticator.kt")
        self.assertIn("if (!workspaceActivated && !wasLoggedIn) return", auth)
        self.assertIn("workspaceActivated = true", auth)
        self.assertIn('steamAuthenticator.activateWorkspace()', self.read("MainActivity.kt"))

if __name__ == "__main__":
    unittest.main()

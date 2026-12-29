"""Regression contracts: adapters clarify authority, never broaden it."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class InstallationAdapters(unittest.TestCase):
    def read(self, path):
        return (ROOT / path).read_text()

    def test_managed_backend_is_single_and_fixed(self):
        di = self.read("di/AppModule.kt")
        self.assertIn("single<GameInstallationAdapter> { CinderboxInstallationAdapter }", di)
        self.assertIn("ModFileManager(androidContext(), get(), get<GameInstallationAdapter>())", di)
        self.assertIn("ModDownloadManager(androidContext(), get())", di)
        self.assertNotIn("ExternalGameInstallationAdapter", di)
        backend = self.read("cinderbox/CinderboxInstallationAdapter.kt")
        for path in ("ROOT_DIR", "GAME_FILES_DIR", "MODS_DIR", "SAVES_DIR", "SMAPI_DIR"):
            self.assertIn("CinderboxPaths." + path, backend)

    def test_external_adapter_is_not_a_write_backend(self):
        contract = self.read("installation/GameInstallationAdapter.kt")
        external = contract.split("class ExternalGameInstallationAdapter", 1)[1]
        self.assertIn("setOf(InstallationCapability.INSPECT_GAME)", external)
        self.assertNotIn("MANAGE_MODS", external)
        self.assertIn("check(supports(capability))", contract)
        self.assertIn("GameSessionObservation.UNKNOWN", contract)
        manager = self.read("mods/ModFileManager.kt")
        self.assertIn("installation.requireLocation(InstallationLocation.MODS", manager)
        self.assertIn("installation.supports(InstallationCapability.MANAGE_MODS)", manager)
        self.assertIn("CinderboxLabBoundary.requireModsRoot(modsDir)", manager)
        self.assertIn("installation.ownsLocation(InstallationLocation.MODS, modsDir)", manager)

    def test_download_admission_and_service_resolve_same_managed_role(self):
        manager = self.read("mods/ModDownloadManager.kt")
        service = self.read("mods/ModDownloadService.kt")
        for source in (manager, service):
            self.assertIn("requireDownloadStorage()", source)
            self.assertIn("StoragePreflight.requireWritable", source)
            self.assertNotIn("CinderboxPaths", source)
        fm = self.read("mods/ModFileManager.kt")
        self.assertIn("installation.requireLocation(InstallationLocation.MODS,", fm)
        self.assertIn("InstallationCapability.MANAGE_MODS", fm)
        self.assertIn("ModFileManager(context, ModManifestParser(), installation)", manager)
        self.assertIn("fileManager.requireDownloadStorage()", service)
        self.assertLess(manager.index("StoragePreflight.requireWritable"), manager.index("journal.admit("))

    def test_selected_inspection_cannot_redirect_steam_operations(self):
        screen = self.read("ui/screens/InstallationHealthScreen.kt")
        self.assertIn('putString("inspection_game_dir"', screen)
        self.assertNotIn('putString("game_dir"', screen)
        self.assertIn("ExternalGameInstallationAdapter(File(observedPath))", screen)
        self.assertIn("LaunchedEffect(observedPath, refresh)", screen)
        self.assertIn("CinderboxLabBoundary.requirePrivate(File(observedPath))", screen)
        guard = self.read("local/CinderboxDownloadDestination.kt")
        self.assertIn("path == destination.path", guard)
        self.assertIn("EXISTING_GAME_PROTECTED", guard)
        self.assertIn("StoragePreflight.requireWritable(selected)", guard)
        service = self.read("download/GameDownloadService.kt")
        for check in ("CinderboxDownloadDestination.requireWritableForInstall", "recovery.requireMatching",
                      "R43CUpdateSafety.requireProductionQuiescence"):
            self.assertIn(check, service)

    def test_local_models_use_backend_bound_session_and_layout_events(self):
        vm = self.read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertNotIn("CinderboxPaths", vm)
        self.assertNotIn("CinderboxLayoutEvents", vm)
        self.assertIn("fileManager.installation.observeGameSession(context)", vm)
        self.assertIn("installationId != fileManager.installation.id", vm)
        self.assertIn("InstallationCapability.SAVE_PROFILE_BINDINGS", vm)
        adapter = self.read("cinderbox/CinderboxInstallationAdapter.kt")
        self.assertIn("OrganizationGameProbe.observe(context)", adapter)
        self.assertIn("if (BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN", adapter)

if __name__ == "__main__":
    unittest.main()

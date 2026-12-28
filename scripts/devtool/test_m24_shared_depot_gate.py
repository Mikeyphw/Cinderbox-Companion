"""M24 safety checks follow the fixed installation adapter, not obsolete calls."""
import unittest
from pathlib import Path
from m24_shared_depot_gate import PATHS, check, setup_contract

ROOT = Path(__file__).resolve().parents[2]


class SharedDepotSetupTests(unittest.TestCase):
    def setUp(self):
        self.sources = [(ROOT / p).read_text(encoding='utf8') for p in (PATHS[4], PATHS[5], *PATHS[8:])]

    def reject(self, index, old, new, predicate):
        mutated = self.sources.copy()
        self.assertIn(old, mutated[index])
        mutated[index] = mutated[index].replace(old, new, 1)
        self.assertFalse(setup_contract(*mutated)[predicate])

    def test_source_and_hashes_include_adapter_dependencies(self):
        receipt = check()
        self.assertEqual(receipt['overall'], 'PASS_M24_SHARED_DEPOT_SETUP_SOURCE', receipt['checks'])
        self.assertEqual(set(receipt['sha256']), set(PATHS))
        self.assertFalse(receipt['release_qualified'])
        self.assertFalse(receipt['game_files_modified'])

    def test_preflight_must_use_loader_capability(self):
        self.reject(0, 'InstallationLocation.LOADER, InstallationCapability.LOADER_SETUP',
                    'InstallationLocation.GAME, InstallationCapability.STEAM_GAME_DEPLOYMENT',
                    'smapi_preflight_in_catch')

    def test_preflight_must_be_before_transfer_and_inside_error_boundary(self):
        self.reject(0, 'try {\n            // Any denied target permission',
                    '// Any denied target permission', 'smapi_preflight_in_catch')
        self.reject(0, 'errorMessage = e.message ?: "Untrusted SMAPI archive"',
                    'errorMessage = null', 'smapi_preflight_in_catch')

    def test_loader_must_resolve_fixed_managed_role(self):
        self.reject(2, 'InstallationLocation.LOADER -> CinderboxPaths.SMAPI_DIR',
                    'InstallationLocation.LOADER -> CinderboxPaths.DESKTOP_DIR', 'smapi_preflight_in_catch')
        self.reject(3, 'check(supports(capability))', 'check(true)', 'smapi_preflight_in_catch')
        self.reject(4, 'CinderboxLabBoundary.root()', '"/somewhere/else"', 'smapi_preflight_in_catch')

    def test_real_package_observation_not_cache_or_other_package(self):
        self.reject(1, 'installation.observePackage(context).version',
                    'releaseChecker.getInstalledVersion(GitHubReleaseChecker.KEY_CINDERBOX_VERSION)',
                    'installed_package_read')
        self.reject(2, 'const val PACKAGE_NAME = "com.game.cinderbox"',
                    'const val PACKAGE_NAME = "other.package"', 'installed_package_read')
        self.reject(2, 'context.packageManager.getPackageInfo(PACKAGE_NAME, 0)',
                    'context.packageManager.getPackageInfo("other.package", 0)', 'installed_package_read')

    def test_lab_does_not_observe_production_package(self):
        self.reject(2, 'fun observePackage(context: Context): PackageObservation = if (BuildConfig.CBNX_LAB)',
                    'fun observePackage(context: Context): PackageObservation = if (false)', 'installed_package_read')


if __name__ == '__main__':
    unittest.main()

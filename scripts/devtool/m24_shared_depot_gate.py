#!/usr/bin/env python3
"""Source-bound M24 shared Steam depot + auxiliary UI safety acceptance."""
from __future__ import annotations
import hashlib
import json
from pathlib import Path
import re
ROOT=Path(__file__).resolve().parents[2]
PATHS=(
'app/src/main/java/com/sdvsync/steam/SteamContentService.kt',
'app/src/main/java/com/sdvsync/download/GameDownloadService.kt',
'app/src/main/java/com/sdvsync/download/M24DepotManifestCrosscheck.kt',
'app/src/main/java/com/sdvsync/download/M24SharedDepotBinding.kt',
'app/src/main/java/com/sdvsync/download/GameDownloadManager.kt',
'app/src/main/java/com/sdvsync/ui/viewmodels/GameDownloadViewModel.kt',
'app/src/main/java/com/sdvsync/ui/screens/GameDownloadScreen.kt',
'app/src/test/java/com/sdvsync/download/M24SharedDepotBindingTest.kt',
'app/src/main/java/com/sdvsync/cinderbox/CinderboxInstallationAdapter.kt',
'app/src/main/java/com/sdvsync/installation/GameInstallationAdapter.kt',
'app/src/main/java/com/sdvsync/cinderbox/CinderboxPaths.kt',
'app/src/main/java/com/sdvsync/cinderbox/CinderboxLabBoundary.kt',
)

def setup_contract(mgr: str, vm: str, adapter: str, contract: str, paths: str, boundary: str) -> dict:
    # WORK03 moved the fixed path and package observation into the installation
    # adapter. Follow the actual call chain, not the obsolete direct calls.
    download = mgr.partition('suspend fun downloadSmapiZip()')[2].partition(
        'suspend fun extractSmapiFromCache()')[0]
    before, _, rest = download.partition('try {')
    guarded, _, error = rest.partition('} catch (e: Exception) {')
    loader = re.search(
        r'StoragePreflight\.requireWritable\(CinderboxInstallationAdapter\.requireLocation\(\s*'
        r'InstallationLocation\.LOADER,\s*InstallationCapability\.LOADER_SETUP\)\)',
        guarded,
    )
    preflight = (
        '_smapiProgress.value = SmapiSetupProgress(isDownloading = true)' in before
        and loader is not None
        and 'StoragePreflight.requireWritable' not in before
        and 'releaseChecker.getLatestRelease(' in guarded
        and loader.start() < guarded.index('releaseChecker.getLatestRelease(')
        and 'if (e is kotlinx.coroutines.CancellationException) throw e' in error
        and 'errorMessage = e.message ?: "Untrusted SMAPI archive"' in error
        and 'InstallationLocation.LOADER -> CinderboxPaths.SMAPI_DIR' in adapter
        and 'InstallationCapability.LOADER_SETUP' in adapter
        and 'check(supports(capability))' in contract
        and 'checkNotNull(location(role))' in contract
        and 'val SMAPI_DIR: String get() = "$ROOT_DIR/smapi-internal"' in paths
        and 'val ROOT_DIR: String get() = CinderboxLabBoundary.root()' in paths
        and 'fun root(): String = if (!BuildConfig.CBNX_LAB)' in boundary
        and 'checkNotNull(labHome)' in boundary
    )

    observation = adapter.partition('fun observePackage(context: Context)')[2]
    package_read = (
        'private val installation = CinderboxInstallationAdapter' in vm
        and re.search(r'private fun installedCinderboxVersionFromPackage\(\): String\?\s*=\s*'
                      r'installation\.observePackage\(context\)\.version', vm) is not None
        and 'cinderboxPackageInstalled = installedCinderboxVersionFromPackage() != null' in vm
        and vm.count('cinderboxPackageInstalled = installedCinderboxPackage != null') >= 2
        and 'const val PACKAGE_NAME = "com.game.cinderbox"' in adapter
        and re.search(r'= if \(BuildConfig\.CBNX_LAB\) \{[^}]*'
                      r'PackageObservation\(null, false\)\s*\} else try \{\s*'
                      r'PackageObservation\(context\.packageManager\.getPackageInfo\(PACKAGE_NAME, 0\)'
                      r'\.versionName \?: "installed", true\)', observation, re.S) is not None
        and 'catch (_: android.content.pm.PackageManager.NameNotFoundException)' in observation
        and 'PackageObservation(null, true)' in observation
        and 'catch (_: SecurityException)' in observation
        and observation.count('PackageObservation(null, false)') == 2
    )
    return {'smapi_preflight_in_catch': preflight, 'installed_package_read': package_read}

def check(root: Path = ROOT) -> dict:
    data={}
    for path in PATHS:
        dest=root/path
        if not dest.is_file() or dest.is_symlink(): raise RuntimeError('SOURCE_MISSING_OR_LINK:'+path)
        data[path]=dest.read_text(encoding='utf8')
    pcs=data[PATHS[0]];svc=data[PATHS[1]];cross=data[PATHS[2]];bind=data[PATHS[3]]
    mgr=data[PATHS[4]]; vm=data[PATHS[5]];ui=data[PATHS[6]];test=data[PATHS[7]]
    predicates={
      'pinned_live_parent_pics':all(x in pcs for x in ('sharedDepotFromApps','depot["depotfromapp"]','resolveSharedDepotManifests(', 'picsGetProductInfo(app = PICSRequest(parentId, token))', 'withTimeout(15_000)', 'appInfo = payload.apps[parentId]')),
      'live_source_no_cache_fallback':'loadManifestFromFile' not in pcs and 'getSharedDepotManifestIdsFromCache' not in pcs,
      'merge_guard':all(x in bind for x in ('inherited.keys == parents.keys','direct.keys intersect inherited.keys','Invalid authenticated PICS manifest set')),
      'service_enforces_full_binding':all(x in svc for x in ('M24SharedDepotBinding.merge(directIds, sharedSources, inheritedIds)', 'sessionDepotManifestIds == ids', 'recheckBranch()', 'M24DepotManifestCrosscheck.verify(root, depotIds, completedDepots)')),
      'negative_completed_depot_guard':all(x in cross for x in ('check(missing.isEmpty())','completedDepots - picsIds.keys')),
      'no_unverified_override':'allowUnverified' not in svc and 'skipManifestCheck' not in svc,
      **setup_contract(mgr, vm, *(data[p] for p in PATHS[8:])),
      'apk_cache_only':'_cinderboxProgress.value = CinderboxDownloadProgress(isDownloading = true)\n        withContext(Dispatchers.IO) {\n            try {' in mgr and 'StoragePreflight.requireWritable(File(CinderboxPaths.DESKTOP_DIR))' not in mgr,
      'visible_errors': all(token in ui for token in (
        'smapiProgress.errorMessage != null',
        'cinderboxProgress.errorMessage != null',
        'R46ErrorPanel(R46UiErrorArea.SMAPI)',
        'R46ErrorPanel(R46UiErrorArea.CINDERBOX)',
      )),
      'no_redundant_cinderbox_button':'if (!packageInstalled || (updateAvailable && latestVersion != null)) WorkspacePrimaryButton' in ui,
      'smapi_overwrite_confirmation':'confirmSmapiReplacement' in ui and 'Replace existing SMAPI?' in ui,
      'negative_unit_cases':all(x in test for x in ('partialParentCannotAuthorize','spuriousParentDepotCannotAuthorize','mismatchedDirectDepotCannotAuthorize')),
    }
    return {'schema_version':1,'producer':'cinderbox-m24-shared-depot-and-setup-source','overall':
        'PASS_M24_SHARED_DEPOT_SETUP_SOURCE' if all(predicates.values()) else 'FAILED_OR_BLOCKED',
        'checks':{k:'PASS' if v else 'FAIL' for k,v in predicates.items()},
        'sha256':{p:hashlib.sha256((root/p).read_bytes()).hexdigest() for p in PATHS},
        'real_steam_download_verified':False,'valve_signature_verified':False,
        'release_qualified':False,'game_files_modified':False}
def main():
    try: record=check()
    except Exception as e:
        print(json.dumps({'overall':'FAILED_OR_BLOCKED','failure_code':type(e).__name__},sort_keys=True));return 1
    print(json.dumps(record,sort_keys=True))
    return 0 if record['overall'].startswith('PASS_') else 1
if __name__=='__main__':raise SystemExit(main())

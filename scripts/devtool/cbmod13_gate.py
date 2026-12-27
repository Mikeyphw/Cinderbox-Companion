#!/usr/bin/env python3
"""CB-MOD13 read-only diagnostics and bounded evidence source contract."""
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]

def check(root=ROOT, reader=None):
    read = reader or (lambda path: (root / path).read_text(encoding='utf-8'))
    base = 'app/src/main/java/com/sdvsync/'
    scanner = read(base+'mods/ModConflictScanner.kt')
    policy = read(base+'mods/ModConflictPolicy.kt')
    manager = read(base+'mods/ModFileManager.kt')
    vm = read(base+'ui/viewmodels/ModManagerViewModel.kt')
    panel = read(base+'ui/screens/ModConflictPanel.kt')
    health = read(base+'ui/screens/ModHealthDialog.kt')
    for forbidden in ('Files.delete', 'Files.write', 'Files.move', 'Files.copy', 'renameTo(', 'deleteRecursively(',
                      'mkdirs(', 'recover(', 'installFromZip(', 'NexusModSource', 'http://', 'https://'):
        assert forbidden not in scanner and forbidden not in policy, forbidden
    for guard in ('NOFOLLOW_LINKS', 'PlatformStoragePaths.inspect', 'ModTreePaths.resolve', 'MAX_FILES',
                  'MAX_HASH_BYTES', 'MAX_PATH_CHARS', 'MAX_SCOPE_KEYS', 'MAX_JSON_TOTAL', 'MAX_PATCHES', 'MAX_INCLUDES', 'MAX_FINDINGS', 'boundedJson(text)',
                  'MessageDigest.getInstance("SHA-256")', 'owned[relative]', 'visiting.add(relative)'):
        assert guard in scanner, guard
    for kind in ('IDENTICAL_PAYLOAD', 'DLL_NAME', 'COMPETING_LOAD', 'DATA_ENTRY_OVERLAP', 'SHARED_DATA_TARGET',
                 'SHARED_ASSET_TARGET', 'bracketSource', 'separatedSource'):
        assert kind in policy, kind
    assert 'ModConflictScanner.scan(modsDir, ModHealth.scan(modsDir, parser::parse))' in manager
    assert 'val result = fileManager.scanConflicts()' in vm
    assert 'onClick = model::scanModConflicts' in panel and 'LaunchedEffect' not in panel
    assert 'ModConflictPanel(model, state' in health and '"Conflicts"' in health
    assert 'scan.complete' in panel and 'log may be from an older session' in panel
    assert 'Copy paths and repair guidance' in panel and 'File owners' in panel
    for forbidden in ('installFromZip(', 'enableMod(', 'disableMod(', 'removeMod(', 'commitOrganization(', 'NexusModSource'):
        assert forbidden not in panel
    device = read('app/src/androidTest/java/com/sdvsync/mods/ModConflictScannerDeviceTest.kt')
    assert 'staticContentPatcherIncludesAndDataOverlapAreReadOnly' in device
    assert 'includeCycleAndMissingFileCannotProduceCleanScan' in device
    assert 'com.sdvsync.mods.ModConflictScannerDeviceTest' in read('scripts/devtool/ux08a_emulator_ci.sh')
    return 'CBMOD13_CONFLICT_OBSERVATION_BOUNDARY_PASS'

if __name__ == '__main__':
    print(check())

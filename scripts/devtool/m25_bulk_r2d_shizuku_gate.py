#!/usr/bin/env python3
"""Shizuku-read-only game-session diagnostic; no new live Mods write callers."""
from pathlib import Path
import json,re
ROOT=Path(__file__).resolve().parents[2]
def text(relative):
 p=ROOT/relative
 assert p.is_file() and not p.is_symlink(),relative
 return p.read_text(encoding='utf-8')
aidl=text('app/src/main/aidl/com/sdvsync/fileaccess/IFileService.aidl')
service=text('app/src/main/java/com/sdvsync/fileaccess/FileService.kt')
shizuku=text('app/src/main/java/com/sdvsync/fileaccess/ShizukuFileAccess.kt')
probe=text('app/src/main/java/com/sdvsync/mods/GameSessionSafety.kt')
vm=text('app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt')
screen=text('app/src/main/java/com/sdvsync/ui/screens/ModManagerScreen.kt') + text('app/src/main/java/com/sdvsync/ui/screens/ModOrganizationDialog.kt')
tests=text('app/src/test/java/com/sdvsync/mods/GameSessionPrivilegedProviderTest.kt')
manager=text('app/src/main/java/com/sdvsync/mods/ModFileManager.kt')
engine=text('app/src/main/java/com/sdvsync/mods/ModBulkTransaction.kt')
assert 'int queryGameProcessStatus() = 9;' in aidl
assert 'override fun queryGameProcessStatus(): Int {' in service
assert '[ "${\'$\'}uid" = 2000 ]' in service
assert 'pidof com.chucklefish.stardewvalley' in service
assert 'ps -A -o NAME' in service
assert 'process.waitFor(4, TimeUnit.SECONDS)' in service
assert 'process.exitValue().takeIf { it == 40 || it == 41 } ?: 0' in service
assert 'queryGameProcessStatus()' in shizuku and 'withTimeoutOrNull(2500L)' in shizuku
# FINAL06 adds exact restore, snapshot export and config read to the existing
# descriptor transport. FINAL08 also carries config-presence metadata in the inventory.
# FINAL11 adds the bounded read-only console endpoint and invalidates old UserServices.
assert '.version(11)' in shizuku
assert 'byte[] readSmapiConsoleWindow() = 16;' in aidl
assert 'Shizuku.pingBinder()' in shizuku and 'Shizuku.checkSelfPermission()' in shizuku
assert 'fun fromProviders(shizukuCode: Int?, rootFallback:' in probe
assert 'fromRootProbeExit(shizukuCode)' in probe
assert 'permitsLiveBulkWrite(observation: GameSessionObservation): Boolean = false' in probe
organization_probe=text('app/src/main/java/com/sdvsync/mods/OrganizationGameProbe.kt')
assert 'ShizukuFileAccess.queryGameStatus()' in organization_probe
assert 'isRootExplicitlyEnabled()' in organization_probe
assert 'fileManager.installation.observeGameSession(context)' in vm
assert 'OrganizationGameProbe.observe(context)' in (ROOT/'app/src/main/java/com/sdvsync/cinderbox/CinderboxInstallationAdapter.kt').read_text()
assert 'Check game status' in screen and 'Live bulk apply is not enabled' in screen
assert 'stopped' in screen and 'GameSessionObservation.RUNNING' in screen
assert 'fun applyBulk' not in vm and 'bulkTransactions.apply(' not in vm
assert 'commitIsolatedBulkFixture' not in vm
assert 'bulkTransactions.apply(' not in screen
assert 'fun applyBulk' not in manager
assert 'commitIsolatedBulkFixture' in manager
assert 'java.lang.Runtime.getRuntime()' not in engine
cases=re.findall(r'@Test fun (\w+)\(',tests)
assert len(cases)==len(set(cases))==5,cases
release=json.loads(text('docs/security/M3_RELEASE_POLICY.json'))
for key in ('release_enabled','publication_enabled','automatic_device_install','device_qualification_complete'):
 assert release[key] is False,key
print('M25_03_R2D_SHIZUKU_FIRST_ROOT_FALLBACK_PASS',len(cases))

#!/usr/bin/env python3
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]

def check(root=ROOT, reader=None):
    read = reader or (lambda name: (root/name).read_text(encoding='utf-8'))
    base = 'app/src/main/java/com/sdvsync/'
    policy = read(base+'mods/AdvancedLoadoutPolicy.kt')
    switch = read(base+'mods/ProfileSwitchReceipt.kt')
    vault = read(base+'mods/ProfileConfigVault.kt')
    store = read(base+'mods/ModDataStore.kt')
    manager = read(base+'mods/ModFileManager.kt')
    vm = read(base+'ui/viewmodels/ModManagerViewModel.kt')
    panel = read(base+'ui/screens/AdvancedLoadoutsDialog.kt')
    main = read(base+'MainActivity.kt')
    save = read(base+'ui/screens/ApprovedSaveDeepScreen.kt')
    local = read(base+'ui/screens/MyModsScreen.kt')
    for marker in ('includeRequired', 'omitMissing', 'it.isRequired', 'contentPackFor', 'dependency cycle', 'afterFingerprint'):
        assert marker in policy, marker
    assert 'ProfileSwitchStore(context.noBackupFilesDir, modsDir)' in manager and 'ProfileConfigVault(context.noBackupFilesDir, modsDir)' in manager
    assert 'profileSwitches.prepare(current, fresh)' in manager and 'applyOrganization(physical, fresh.preview.fingerprint)' in manager
    assert 'physicalWitness(physical) == plan.filesystemWitness' in manager
    assert 'undo.status(current) == "UNDO_AVAILABLE"' in manager
    assert 'ModOrganization.permitsReviewedWrite(stopped, observation)' in manager
    assert 'StandardCopyOption.ATOMIC_MOVE' in switch and 'modsRoot.canonicalPath' in switch
    for marker in ('MAX_BACKUPS', 'MAX_FILE', 'MAX_TOTAL', 'NOFOLLOW_LINKS', 'PlatformStoragePaths.inspect',
                   'mod.manifest.version == item.version', 'preview(review.snapshotId, review.item.uniqueId, mods) == review',
                   'Before config restore', 'StandardCopyOption.ATOMIC_MOVE'):
        assert marker in vault, marker
    assert vault.index('publish(review.profileId, "Before config restore"') < vault.index('Files.move(stage.toPath(), dest.toPath()')
    assert 'context.modDataStore.edit' in store and 'decodeSaveProfiles' in store and 'bindSaveProfile' in store
    assert 'AdvancedLoadoutPolicy.validSaveName(save)' in store
    assert 'Production saves unavailable in isolated lab' in vm and 'check(save in localLoadoutSaves())' in vm
    assert 'PortableProfileCodec.import' in vm and 'PortableProfileCodec.export' in vm
    assert 'AdvancedLoadoutsDialog(viewModel' in local
    assert 'route = "save_loadout/{saveFolderName}"' in main and 'onOpenLoadout' in save
    assert 'Switch profile' in panel and 'Undo last switch' in panel
    assert 'model.switchAdvancedLoadout(plan, true)' in panel and 'Create profile copy' in panel
    assert 'initialSave = name' in main
    for forbidden in ('NexusModSource', 'startDownload(', 'installFromZip(', 'launchGame(', 'syncSave('):
        assert forbidden not in panel and forbidden not in policy and forbidden not in vault
    return 'CBMOD14_ADVANCED_LOADOUT_BOUNDARY_PASS'

if __name__ == '__main__':
    print(check())

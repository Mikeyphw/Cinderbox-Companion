#!/usr/bin/env python3
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]

def check(root=ROOT):
    base = root / 'app/src/main/java/com/sdvsync'
    read = lambda path: (base / path).read_text(encoding='utf-8')
    ui = read('ui/screens/AdvancedUpdatesDialog.kt')
    local = read('ui/screens/MyModsScreen.kt')
    policy = read('mods/AdvancedUpdatePolicy.kt')
    store = read('mods/AdvancedUpdateStore.kt')
    service = read('mods/ModDownloadService.kt')
    vm = read('ui/viewmodels/ModManagerViewModel.kt')
    assert 'AdvancedUpdatesDialog(viewModel' in local
    assert 'NexusModSource' not in local
    assert ui.index('Text("Load files")') > ui.index('nexus.getModFiles(id)')
    assert 'LaunchedEffect(store)' in ui and 'try { refresh() }' in ui
    assert 'Select all eligible' in ui and 'Choose older version' in ui
    assert 'withDependencyBinding' in store and 'withVerified' in store and 'edit.commit()' in store
    assert 'incoming[file.uniqueId]?.singleOrNull()?.version == file.targetVersion' in policy
    assert 'incoming.values.all { it.size == 1 }' in policy and 'change.folder == installed[id]?.singleOrNull()?.folderName' in store
    assert 'fileManager.installRequestedArchive(tmp, item.source, item.modId, item.fileId' in service
    manager = read('mods/ModFileManager.kt')
    assert 'updates.withRequestedBinding(source, modId, fileId, plan.inventory, preview.storageBinding)' in manager
    assert 'updates.verify(plan.inventory, source, modId, fileId, preview)' in manager
    assert 'updateStore.verify(fileManager.observeInstalledModsForInstallReview(' in vm
    assert 'updateStore.withVerified(' in vm
    assert 'NexusBrowserLauncher.open(context, url)' in ui
    assert 'installFromZip(' not in ui and 'startDownload(' not in ui
    return 'CBMOD12_ADVANCED_UPDATE_BOUNDARY_PASS'

if __name__ == '__main__':
    print(check())

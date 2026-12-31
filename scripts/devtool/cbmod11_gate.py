#!/usr/bin/env python3
"""Source contracts for the independent offline/My Mods and Discover boundaries."""
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]

def read(root, name):
    path = root / name
    assert path.is_file() and not path.is_symlink(), name
    return path.read_text(encoding='utf-8')

def check(root=ROOT, reader=read):
    base = 'app/src/main/java/com/sdvsync/'
    local = reader(root, base+'ui/screens/MyModsScreen.kt')
    discover = reader(root, base+'ui/screens/ApprovedModsScreen.kt')
    main = reader(root, base+'MainActivity.kt')
    home = reader(root, base+'ui/screens/HomeScreen.kt')
    manager = reader(root, base+'ui/viewmodels/ModManagerViewModel.kt')
    browse = reader(root, base+'ui/viewmodels/ModBrowseViewModel.kt')
    files = reader(root, base+'mods/ModFileManager.kt')
    local_route = main.split('listOf(WorkspaceTab.LIBRARY, WorkspaceTab.PROFILES, WorkspaceTab.UPDATES)', 1)[1].split('composable(WorkspaceTab.HEALTH.route)', 1)[0]
    remote_route = main.split('composable("discover") {', 1)[1].split('composable("mods_browse")', 1)[0]
    assert 'ApprovedModsScreen(' in local_route and 'ApprovedDiscoverScreen(' not in local_route
    assert 'onOpenDiscover = { navigateToPrimaryTab(WorkspaceTab.EXPLORE.route) }' in local_route
    assert 'ApprovedDiscoverScreen(' in remote_route and 'ApprovedModsScreen(' not in remote_route
    assert 'onOpenExactNexusSelection = { modId, fileId ->' in remote_route
    assert '?.set("cbnx01_selected_file_id", fileId)' in remote_route
    assert 'onOpenQueue = { navController.navigate("download_queue") }' in remote_route
    assert 'onOpenQueue = { parentNavController.navigate("download_queue") }' in local_route
    assert 'ApprovedHomeHero(onOpenDiscover)' in home and '"Explore available mods and updates", onOpenDiscover)' in home
    assert '"Inspect local mod library", onOpenMods' in home
    assert 'ModManagerViewModel = koinViewModel()' in local and 'ModsPane.INSTALLED' in local
    for forbidden in ('ModBrowseViewModel', 'NexusModSource', 'AsyncImage(', 'getNexusApiKey(',
                      'browseViewModel.', 'onOpenExactNexusSelection', 'ModBrowseScreen('):
        assert forbidden not in local, 'CBMOD11_LOCAL_ONLINE_COUPLING:'+forbidden
    assert 'ModBrowseViewModel = koinViewModel()' in discover
    for forbidden in ('ModManagerViewModel', 'state.installedMods', 'state.profiles', 'onOpenAdvancedMods'):
        assert forbidden not in discover, 'CBMOD11_DISCOVER_LOCAL_MANAGER_COUPLING:'+forbidden
    assert 'item { ModQueueActivity(onOpenQueue) }' in local and 'item { ModQueueActivity(onOpenQueue) }' in discover
    assert 'browseViewModel.search(it)' in discover and 'savedCards.values.toList()' in discover
    assert 'cbnx01.mods.open-by-id' in discover and 'cbnx01.mods.open-by-id' not in local
    local_load = manager.split('fun loadInstalledMods()',1)[1].split('fun checkForUpdates()',1)[0]
    assert 'fileManager.listInstalledModsForDisplay()' in local_load
    assert 'checkForUpdates()' not in local_load and 'updateChecker.' not in local_load, 'CBMOD11_IMPLICIT_NETWORK_REFRESH'
    assert local_load.index('isLoading = false') < local_load.index('dataStore.getUpdateCache()')
    assert 'Cached update metadata unavailable' in local_load
    assert 'updateChecker.checkDetailed(observed, updateContext = fileManager.updateRuntimeContext())' in manager.split('fun checkForUpdates()',1)[1]
    assert 'fileManager.observeInstalledModsForUpdate()' in manager.split('fun checkForUpdates()',1)[1]
    assert 'fileManager.observeInstalledModsForCatalog()' in browse and 'fileManager.listInstalledMods()' not in browse
    assert 'installedStatusUnavailable = true' in browse
    assert 'fun observeInstalledModsForCatalog(): List<InstalledMod> = scanInventory(withSize = false)' in files
    return 'CBMOD11_LOCAL_DISCOVER_BOUNDARY_PASS'

if __name__ == '__main__':
    print(check())

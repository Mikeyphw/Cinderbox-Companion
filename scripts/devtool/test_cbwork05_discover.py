"""Read-only, independent Discover tabs and source-bound provider metadata."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

class NativeDiscover(unittest.TestCase):
    def read(self, name):
        return (ROOT / name).read_text()

    def test_native_tabs_have_independent_keys_and_legacy_scope(self):
        main = self.read("MainActivity.kt")
        self.assertIn('key = "workspace-discover-${tab.name}"', main)
        self.assertIn('key = "workspace-discover-COLLECTIONS"', main)
        self.assertIn('onOpenSearch = { navigateToPrimaryTab(WorkspaceTab.SEARCH.route) }', main)
        model = self.read("ui/viewmodels/ModBrowseViewModel.kt")
        self.assertIn('check(surface == null)', model)
        self.assertIn('savedState["workspaceCategory"]', model)
        self.assertIn('if (surface == null) it.copy(filters = saved) else it', model)

    def test_idle_search_category_saved_and_collection_do_not_fetch_mod_catalog(self):
        model = self.read("ui/viewmodels/ModBrowseViewModel.kt")
        for marker in ('CatalogSurface.SEARCH -> query.isNotBlank()',
                       'CatalogSurface.CATEGORIES -> filters.categoryName.isNotBlank()',
                       'CatalogSurface.SAVED, CatalogSurface.COLLECTIONS -> false',
                       'if (!admitted || needsMore || !_state.value.hasApiKey) return'):
            self.assertIn(marker, model)
        self.assertIn('directoryJob?.cancel()', model)
        self.assertIn('collectionJob?.cancel()', model)

    def test_saved_cards_are_offline_even_when_connected(self):
        ui = self.read("ui/screens/ApprovedModsScreen.kt")
        for marker in ('workspaceTab != WorkspaceTab.SAVED',
                       'offlineMetadataOnly = filter == DiscoverFilter.SAVED',
                       'if (!offlineMetadataOnly && !mod.pictureUrl.isNullOrBlank())',
                       'Search saved mods', 'Open live Nexus details',
                       'if (filter == DiscoverFilter.SAVED)\n                                    offlineSavedId = id'):
            self.assertIn(marker, ui)
        self.assertNotIn('ModManagerViewModel', ui)

    def test_provider_directory_and_collections_are_game_scoped(self):
        api = self.read("mods/api/NexusModSource.kt")
        policy = self.read("mods/api/NexusWorkspaceDirectory.kt")
        self.assertIn('games/$GAME_DOMAIN.json', api)
        self.assertIn('createNexusCollectionOperation(offset)', api)
        for marker in ('game.optString("domain_name") == GAME', 'collectionsV2(',
                       '"gameDomain" to listOf', 'node.optJSONObject("game")?.optString("domainName") != GAME',
                       'node.optString("collectionStatus") != "listed"', 'val next = offset + nodes.length()'):
            self.assertIn(marker, policy)
        for forbidden in ('downloadLink', 'modFiles', 'mutation ', 'installFromZip'):
            self.assertNotIn(forbidden, policy)

    def test_collection_ui_explicit_read_only_and_exact_mod_handoff_unchanged(self):
        ui = self.read("ui/screens/WorkspaceToolsScreen.kt").split("fun WorkspaceCollectionsScreen", 1)[1]
        for marker in ('model.loadCollections()', 'model.loadCollections(append = true)', 'nexusCollectionUrl(collection.slug)', 'View on Nexus'):
            self.assertIn(marker, ui)
        for forbidden in ('startDownload(', 'installFromZip(', 'ModManagerViewModel', 'applyProfile('):
            self.assertNotIn(forbidden, ui)
        discover = self.read("ui/screens/ApprovedModsScreen.kt")
        self.assertIn('onOpenExactNexusSelection(target.modId, target.fileId)', discover)

if __name__ == "__main__":
    unittest.main()

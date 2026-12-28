"""UX-05 host contract and fail-closed negative checks, no SDK or network."""
import unittest
from unittest.mock import patch
import ux_05_mods_gate as gate

VIEW='app/src/main/java/com/sdvsync/ui/screens/ApprovedModsScreen.kt'
MAIN='app/src/main/java/com/sdvsync/MainActivity.kt'
LOCAL='app/src/main/java/com/sdvsync/ui/screens/MyModsScreen.kt'

def combined(): return gate.source(LOCAL)+'\n'+gate.source(VIEW)

class ModsUxContract(unittest.TestCase):
    def test_main_source_and_service_safety(self):
        result=gate.check()
        self.assertTrue(result['real_mod_inventory'])
        self.assertFalse(result['automatic_mod_install'])
        self.assertFalse(result['release_enabled'])
        self.assertFalse(result['pixel_parity_verified'])

    def test_each_pane_is_present_and_review_routes_are_explicit(self):
        s=combined()
        for pane in ('fun ApprovedDiscoverScreen(', 'INSTALLED("Installed")',
                     'UPDATES("Updates")', 'PROFILES("Profiles")'):
            self.assertIn(pane,s)
        self.assertIn('onOpenAdvancedMods',s)
        self.assertIn('onOpenInstalledMod(mod.manifest.uniqueID)',s)
        self.assertIn('onBrowseMods',s)
        self.assertIn('onOpenRemoteMod(mod.modId, mod.sourceId)',s)

    def test_ui_cannot_toggle_install_or_apply_profiles(self):
        s=combined()
        for method in ('toggleMod(', 'installMod(', 'applyProfile(', 'previewSelectedMods(',
                       'deleteRecursively(', 'startDownload(', 'File('):
            with self.subTest(method=method):self.assertNotIn(method,s)

    def test_previous_mod_manager_and_details_not_replaced(self):
        s=gate.source(MAIN)
        self.assertIn('listOf(WorkspaceTab.LIBRARY, WorkspaceTab.PROFILES, WorkspaceTab.UPDATES)',s)
        self.assertEqual(s.count('composable("mods_advanced")'),1)
        self.assertEqual(s.count('ModManagerScreen('),1)
        self.assertIn('composable("mods_browse")',s)
        self.assertIn('route = "installed_mod/{uniqueId}"',s)
        self.assertIn('route = "mod_detail/{modId}/{source}"',s)
        self.assertIn('onOpenRemoteMod = { modId, source ->',s)

    def test_discover_real_provider_and_user_actions(self):
        s=combined()
        for code in ('ModBrowseViewModel = koinViewModel()', 'browseViewModel.search(it)',
                     'browseViewModel.loadCategory(category)', 'browseViewModel::loadMore',
                     'browseViewModel::retry', 'browse.error', 'browse.hasApiKey',
                     'browse.installedSourceIds', 'AsyncImage(', 'browse.mods',
                     'savedCards.values.toList()', 'readSavedCards(',
                     'bookmarks.edit().putString("cards", savedCardsJson(next.values)).apply()',
                     'selectable(selected = isSelected, role = Role.Tab)',
                     'cinderbox.mods.filter', 'cinderbox.mods.search'):
            with self.subTest(code=code): self.assertIn(code,s)

    def test_missing_nexus_key_is_not_steam_login(self):
        s=combined()
        self.assertIn('Nexus connection required',s)
        self.assertIn('Steam is not required.',s)
        self.assertNotIn('steamAuthenticator.login',s)
        self.assertNotIn('sendSteamGuardCode',s)

    def test_workspace_shell_routes_and_state(self):
        import re
        p = gate.source('app/src/main/java/com/sdvsync/ui/policy/WorkspaceNavigationPolicy.kt')
        chrome = gate.source('app/src/main/java/com/sdvsync/ui/components/WorkspaceChrome.kt')
        main = gate.source(MAIN)
        tabs = re.findall(r'^    ([A-Z_]+)\(Workspace\.([A-Z]+), "([^"]+)", "([^"]+)"\)', p, re.M)
        self.assertEqual(len(tabs), 15)
        self.assertEqual(len({t[2] for t in tabs}), 15)
        self.assertEqual([t[3] for t in tabs if t[1] == 'LOCAL'],
                         ['Library','Profiles','Updates','Health','Backups'])
        self.assertEqual([t[3] for t in tabs if t[1] == 'DISCOVER'],
                         ['Explore','Search','Categories','Collections','Saved'])
        self.assertEqual([t[3] for t in tabs if t[1] == 'STEAM'],
                         ['Saves','Cloud','Backups','Game files','Account'])
        self.assertIn('WorkspaceNavigationPolicy.tabs(selected.workspace)', chrome)
        self.assertIn('role = Role.Tab', chrome)
        self.assertIn('WorkspaceNavigationPolicy.primaryRoute(requested)', main)
        self.assertIn('WorkspaceNavigationPolicy.rememberedTab(workspace, remembered)', main)
        for key in ('lastLocal', 'lastDiscover', 'lastSteam'):
            self.assertIn('var ' + key + ' by rememberSaveable', main)
        self.assertIn('saveState = true', main)
        self.assertIn('restoreState = true', main)
        self.assertIn('showLegacyBottomBar = false', main)
        self.assertNotIn('StardewBottomBar(', main)
        for forbidden in ('startDownload(', 'installFromZip(', 'applyProfile(', 'checkForUpdates(', 'scanInventory('):
            self.assertNotIn(forbidden, chrome)

    def test_negative_source_mutations_are_rejected(self):
        original=gate.source(VIEW)
        reader=gate.source
        for mutation in ('toggleMod(', 'startDownload(', 'applyProfile('):
            self.assertNotIn(mutation,original)
            def modified(rel,root=gate.ROOT):
                content=reader(rel,root)
                return content+'\n// '+mutation+'\n' if rel==VIEW else content
            with self.subTest(mutation=mutation):
                with patch.object(gate,'source',side_effect=modified):
                    with self.assertRaisesRegex(AssertionError,'UX05_UNSAFE_OPERATION_IN_OVERVIEW'):
                        gate.check()

if __name__=='__main__':unittest.main()

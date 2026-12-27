"""Negative boundary mutations must be refused by the CB-MOD11 source gate."""
import unittest
import cbmod11_gate as gate

class SeparationTest(unittest.TestCase):
    def test_source(self):
        self.assertEqual(gate.check(), 'CBMOD11_LOCAL_DISCOVER_BOUNDARY_PASS')

    def test_local_cannot_construct_browse(self):
        self.reject('MyModsScreen.kt', lambda s: s+'\nval online: ModBrowseViewModel = koinViewModel()', 'LOCAL_ONLINE_COUPLING')

    def test_discover_cannot_construct_manager(self):
        self.reject('ApprovedModsScreen.kt', lambda s: s+'\nval local: ModManagerViewModel = koinViewModel()', 'DISCOVER_LOCAL_MANAGER_COUPLING')

    def test_local_refresh_cannot_check_network(self):
        self.reject('ModManagerViewModel.kt', lambda s: s.replace('fun loadInstalledMods() {','fun loadInstalledMods() {\ncheckForUpdates()'), 'IMPLICIT_NETWORK_REFRESH')

    def test_discover_cannot_use_mutating_scan(self):
        self.reject('ModBrowseViewModel.kt', lambda s: s.replace('fileManager.observeInstalledModsForCatalog()', 'fileManager.listInstalledMods()'))

    def reject(self, name, mutate, reason=None):
        def read(root, path):
            source=gate.read(root,path)
            return mutate(source) if path.endswith('/'+name) else source
        if reason:
            with self.assertRaisesRegex(AssertionError,reason): gate.check(reader=read)
        else:
            with self.assertRaises(AssertionError): gate.check(reader=read)

if __name__ == '__main__': unittest.main()

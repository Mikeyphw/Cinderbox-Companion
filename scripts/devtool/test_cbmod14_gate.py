import unittest
import cbmod14_gate as gate

class AdvancedLoadoutContract(unittest.TestCase):
    def test_current_source(self):
        self.assertIn('BOUNDARY_PASS', gate.check())
    def test_missing_restore_preimage_rejected(self):
        def read(path):
            s = (gate.ROOT / path).read_text()
            return s.replace('Before config restore','Other') if path.endswith('ProfileConfigVault.kt') else s
        with self.assertRaises(AssertionError): gate.check(reader=read)
    def test_missing_undo_witness_rejected(self):
        def read(path):
            s = (gate.ROOT / path).read_text()
            return s.replace('receipt.status(current) == "UNDO_AVAILABLE"','true') if path.endswith('ModFileManager.kt') else s
        with self.assertRaises(AssertionError): gate.check(reader=read)
    def test_unexpected_download_rejected(self):
        def read(path):
            s = (gate.ROOT / path).read_text()
            return s + '\nstartDownload(' if path.endswith('AdvancedLoadoutsDialog.kt') else s
        with self.assertRaises(AssertionError): gate.check(reader=read)

import unittest
import cbmod13_gate as gate

class ConflictSourceContract(unittest.TestCase):
    def test_current_source(self):
        self.assertIn('BOUNDARY_PASS', gate.check())
    def test_mutation_refused(self):
        def read(path):
            text = (gate.ROOT / path).read_text()
            return text + '\nFiles.delete(path)' if path.endswith('ModConflictScanner.kt') else text
        with self.assertRaises(AssertionError):
            gate.check(reader=read)
    def test_unbounded_hash_rejected(self):
        def read(path):
            text = (gate.ROOT / path).read_text()
            return text.replace('MAX_HASH_BYTES', 'OTHER') if path.endswith('ModConflictScanner.kt') else text
        with self.assertRaises(AssertionError):
            gate.check(reader=read)
    def test_link_guard_required(self):
        def read(path):
            text = (gate.ROOT / path).read_text()
            return text.replace('NOFOLLOW_LINKS', 'FOLLOW_LINKS') if path.endswith('ModConflictScanner.kt') else text
        with self.assertRaises(AssertionError):
            gate.check(reader=read)

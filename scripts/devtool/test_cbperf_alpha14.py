import importlib.util
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("qualify_archive", ROOT / "scripts/bridge/qualify_performance_archive.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

class Alpha14Contracts(unittest.TestCase):
    def test_alpha14_candidate_receipt_and_reference_exclusion(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            manifest = ROOT / "bridge/CinderboxPerformance/manifest.json"
            self.assertGreaterEqual(int(json.loads(manifest.read_text())["Version"].rsplit(".", 1)[1]), 14)
            archive = root / "cinderbox-performance.zip"
            receipt = root / "receipt.json"
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr("CinderboxPerformance/manifest.json", manifest.read_bytes())
                z.writestr("CinderboxPerformance/CinderboxPerformance.dll", b"MZtest")
            result = MODULE.qualify(archive, manifest, "a"*40, 123, receipt)
            self.assertEqual(result["commit"], "a"*40)
            self.assertEqual(result["native_hook_protocol"], 1)
            self.assertFalse(result["device_qualified"])
            self.assertFalse(result["private_game_reference_qualified"])
            with zipfile.ZipFile(archive, "a") as z:
                z.writestr("CinderboxPerformance/Stardew Valley.dll", b"MZ")
            with self.assertRaises(ValueError):
                MODULE.qualify(archive, manifest, "a"*40, 123, receipt)

    def test_startup_reconciliation_and_pbs_independence(self):
        mod = ROOT / "bridge/CinderboxPerformance"
        code = (mod / "SvoInteropRuntime.cs").read_text()
        plan = (mod / "CpNativeReconciliation.cs").read_text()
        self.assertIn("pbsAssemblies.Length == 1", code)
        self.assertIn("if (legacyArbitration) PrepareOnce(handle)", code)
        self.assertIn("CpNativeReconciliation.TryPlan", code)
        self.assertIn("removals = []", plan)
        self.assertIn("all.Count(x => x.Method == p.Method) != 1", plan)
        self.assertIn("harmony.Unpatch(item.Target, item.Method)", code)

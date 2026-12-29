import importlib.util
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class VisualPerformance(unittest.TestCase):
    def test_scoped_and_bound(self):
        runtime = (MOD / "CpVisualRuntime.cs").read_text()
        for marker in ("CinderboxSmapiMvid", "ModuleVersionId != CpMvid", "ModuleVersionId != expected",
                       'CalledBy(r.imageEdit, "Edit")', 'CalledBy(r.mapEdit, "TryApplyMapPatch")',
                       "Conflicts(r.textureGuards)", "Conflicts(r.mapGuards)", "__args[5] = r.replace!",
                       "MapFinalizer", "return __exception", "Rollback(start)", "PatchImageImpl",
                       "NormalizeTilesheetPathForComparison", "ValidateWarp"):
            self.assertIn(marker, runtime)
        self.assertNotIn("PatchAll(", runtime)
        self.assertNotIn("GetData(", runtime)
        source = (MOD / "ModEntry.cs").read_text()
        self.assertIn("cb_cp_visual", source)
        self.assertIn("visual?.Stop()", source)
        self.assertIn("ContentPatcherTexturePatches { get; set; }", (MOD / "PerformanceConfig.cs").read_text())
        self.assertIn("ContentPatcherMapPatches { get; set; }", (MOD / "PerformanceConfig.cs").read_text())

    def test_mvid_bad_reference(self):
        spec = importlib.util.spec_from_file_location("pack", ROOT / "scripts/bridge/package_performance.py")
        pack = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(pack)
        import tempfile
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "bad.dll"
            p.write_bytes(b"MZ")
            with self.assertRaisesRegex(SystemExit, "Cannot bind Android SMAPI MVID"):
                pack.managed_mvid(p)
        self.assertIn("CinderboxSmapiMvid", (MOD / "CinderboxPerformance.csproj").read_text())

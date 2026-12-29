from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class Cp05(unittest.TestCase):
    def test_narrow_admission(self):
        runtime = (MOD / "CpAssetRuntime.cs").read_text()
        for marker in ('"ApplyEdits"', "target.IsGenericMethod", "SupportedMvid", "Conflicts()",
                       "RawFromAsset", "ReadyStatic(record)", "ReadyStatic(field)", "SerializerQualified()",
                       'name.StartsWith("Data/"', "onWarning != null", "__state.Warned"):
            self.assertIn(marker, runtime)
        self.assertNotIn("PatchAll(", runtime)
        self.assertIn("cb_cp_assets", (MOD / "ModEntry.cs").read_text())
        self.assertIn("public bool ContentPatcherAssetCache { get; set; }", (MOD / "PerformanceConfig.cs").read_text())

    def test_validate_before_replay(self):
        plan = (MOD / "CpAssetPlan.cs").read_text()
        runtime = (MOD / "CpAssetRuntime.cs").read_text()
        for marker in ("EqualityComparer<string>.Default", "StringComparer.OrdinalIgnoreCase",
                       "CpTokenCache.MaxSourceChars", "CpTokenCache.Key", "group.Before",
                       "PrepareReplay", "Observe", "Expected", "data.Remove(edit.Key)"):
            self.assertIn(marker, plan)
        self.assertNotIn("data.Clear()", plan)
        self.assertLess(runtime.index("PrepareReplay"), runtime.index("CpAssetPlan.Apply"))
        self.assertIn('new CpTokenCache(Path.Combine(helper.DirectoryPath, "cache", "cp-asset-v1"))', runtime)

if __name__ == "__main__":
    unittest.main()

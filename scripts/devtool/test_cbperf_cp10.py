from pathlib import Path
import importlib.util
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"
spec = importlib.util.spec_from_file_location("cp07_fixture", ROOT / "scripts/devtool/test_cbperf_cp07.py")
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)

class IncludeOverlay(unittest.TestCase):
    def test_narrow_recursive_scope_and_pinned_guard(self):
        source = (MOD / "CpIncludeRuntime.cs").read_text()
        for marker in ("SupportedMvid", "SupportedBuild", "GetInvalidFields", "SplitLexically", "LoadPatches",
                       "__5?.GetType() != r.include", "[ThreadStatic]", "LoadFinalizer", "lexicalGuards.Any(Foreign)",
                       "CpHookOwnership.HasForeign", "HarmonyPatchType.All, Owner", '__1 != ","', "r.ops.Capture"):
            self.assertIn(marker, source)
        self.assertNotIn('GetMethod("AttemptLoad"', source)
        self.assertNotIn('GetMethod("UnloadPatchesLoadedBy"', source)

    def test_bounded_lexical_cache_no_game_mutation(self):
        source = (MOD / "CpIncludeOps.cs").read_text()
        for marker in ("maxEntries = 1024", "maxBytes = 4 * 1024 * 1024", "MaxInput = 4096", "MaxParts = 256",
                       "yield return part", "property.GetValue(content)", "list.Cast<object>().Any()", "cache.Clear()"):
            self.assertIn(marker, source)
        self.assertNotIn("File.", source)
        self.assertNotIn("SetValue(", source)
        config = (MOD / "PerformanceConfig.cs").read_text()
        self.assertIn("public bool ContentPatcherIncludeOptimization { get; set; }", config)
        self.assertIn('"cp10"', config)

    def test_qualification_rejects_partial_and_mixed_cp10(self):
        def report():
            r = fixture.device_report("cp10", "candidate")
            r["requested"]["ContentPatcherIncludeOptimization"] = True
            for field in ("launchAdapters", "finalAdapters"):
                r[field]["includeOptimization"] = True
                r[field]["includeAnyActive"] = True
            return r
        good = report()
        self.assertIsNone(fixture.comparison.admit(good))
        good["finalAdapters"]["includeOptimization"] = False
        self.assertIn("CP10 adapter admission mismatch", fixture.comparison.admit(good))
        base = fixture.device_report()
        base["launchAdapters"]["includeAnyActive"] = True
        self.assertIn("CP10 adapter admission mismatch", fixture.comparison.admit(base))

if __name__ == "__main__":
    unittest.main()

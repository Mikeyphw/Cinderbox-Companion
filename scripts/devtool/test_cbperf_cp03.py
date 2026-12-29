from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class Cp03(unittest.TestCase):
    def test_session_cache_is_include_only_and_replay_gated(self):
        runtime = (MOD / "CpRuntime.cs").read_text()
        for marker in ("new ParseFrame(runtime, scope == 2)",
                       "__state.Include && runtime.hot.TryGet",
                       "!fromHot && __state.Include && runtime.hot.TryPromote",
                       "runtime.cache.TryRead(__state.Key",
                       "hot.SetEnabled(enabled && mode == CpMode.Replay && !adaptiveConfigured)",
                       "runtime.hot.Forget(__state.Key)",
                       "runtime.SetMode(CpMode.Profile)"):
            self.assertIn(marker, runtime)
        self.assertLess(runtime.index("runtime.cache.TryRead(__state.Key"), runtime.index("runtime.hot.TryPromote"))
        self.assertIn('ContentPatcherMode { get; set; } = "Profile"', (MOD / "PerformanceConfig.cs").read_text())

    def test_bounded_snapshot_and_operator(self):
        hot = (MOD / "CpHotCache.cs").read_text()
        for marker in ("8L * 1024 * 1024", "int limit = 64", "DeepClone()", "Estimate(obj, budget)",
                       "used > budget - cost", "lru.Last", "lock (gate)", "entries.Clear()"):
            self.assertIn(marker, hot)
        self.assertNotIn("File.", hot)
        self.assertIn("cb_cp_hot", (MOD / "ModEntry.cs").read_text())
        project = (ROOT / "bridge/CinderboxPerformance.CPTests/CinderboxPerformance.CPTests.csproj").read_text()
        self.assertIn("CpHotCache.cs", project)

if __name__ == "__main__":
    unittest.main()

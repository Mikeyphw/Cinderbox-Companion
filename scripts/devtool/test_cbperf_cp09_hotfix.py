from pathlib import Path
import importlib.util
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"
spec = importlib.util.spec_from_file_location("cp07_fixture", ROOT / "scripts/devtool/test_cbperf_cp07.py")
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)

class Cp09Hotfix(unittest.TestCase):
    def test_periodic_heap_walk_removed_and_checkpoints_queued(self):
        cp07 = (MOD / "CpQualificationRuntime.cs").read_text()
        cp09 = (MOD / "CpDetailedProfiler.cs").read_text()
        writer = (MOD / "QualificationMetrics.cs").read_text()
        self.assertNotIn("GC.GetTotalMemory", cp07)
        self.assertNotIn("OneSecondUpdateTicked", cp07)
        self.assertIn("last-completed-gc-heap-size-at-checkpoints", cp07)
        self.assertIn("writer.Enqueue", cp07)
        self.assertIn("writer.Enqueue", cp09)
        self.assertIn("Task.Run(Drain)", writer)
        self.assertIn("pending = snapshot", writer)
        self.assertIn("metrics.Capture()", cp09)
        self.assertIn("trace.Capture()", cp09)

    def test_json_guard_profiles_and_native_runtime_evidence(self):
        runtime = (MOD / "CpRuntime.cs").read_text()
        for item in ("ColorConverter", "KeybindConverter", "PointConverter",
                     "Vector2Converter", "RectangleConverter", "CP-token-v3",
                     "core-settings-unqualified", "global-default-factory",
                     "admissionReasons", "model-parity", "settings-changed"):
            self.assertIn(item, runtime)
        native = (MOD / "NativePerformanceInventory.cs").read_text()
        for item in ("StardewModdingAPI.Mobile.AndroidPaths", "UseRawFileCache",
                     "EnableEventProfiling", "PerformanceLogging", "EventProfilingThreshold",
                     "AnimalUpdateOptimizationPatch", "DelayedActionOptimizationPatch",
                     "native-harmony-patch", '"unknown"'):
            self.assertIn(item, native)
        self.assertNotIn("SetValue(", native)
        self.assertNotIn("File.Write", native)

    def test_compare_does_not_mix_native_settings_or_heap_method(self):
        base = [fixture.device_report(run=f"b{i}") for i in range(3)]
        opt = [fixture.device_report("combined", f"o{i}") for i in range(3)]
        for r in opt:
            r["memory"]["measurement"] = "last-completed-gc-heap-size-at-checkpoints"
        self.assertEqual(fixture.comparison.compare(base + opt)["comparisons"], [])
        for r in base:
            r["memory"]["measurement"] = opt[0]["memory"]["measurement"]
        for r in opt:
            r["launchAdapters"]["nativePerformance"] = {"features": ["raw-cache-enabled"]}
        self.assertEqual(fixture.comparison.compare(base + opt)["comparisons"], [])
        for r in base:
            r["launchAdapters"]["nativePerformance"] = opt[0]["launchAdapters"]["nativePerformance"]
        self.assertEqual(len(fixture.comparison.compare(base + opt)["comparisons"]), 1)

if __name__ == "__main__":
    unittest.main()

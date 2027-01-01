from pathlib import Path
import importlib.util
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"
spec = importlib.util.spec_from_file_location("cp07_fixture", ROOT / "scripts/devtool/test_cbperf_cp07.py")
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)


class Cp11(unittest.TestCase):
    def test_narrow_structure_gate_and_isolation(self):
        runtime = (MOD / "CpIncludeRuntime.cs").read_text()
        ops = (MOD / "CpIncludeStructure.cs").read_text()
        for marker in ('GetMethod("ParseBits", [typeof(string), typeof(bool), typeof(bool)])',
                       "lexicalGuards.Any(Foreign)", "CheckOriginal", "!includeScope", "StructurePrefix",
                       "StructurePostfix", "StructureActive", "structure?.Stop()"):
            self.assertIn(marker, runtime)
        for marker in ("MaxNodes", "MaxDepth", "maxEntries", "maxBytes", "private sealed record Node",
                       "new LinkedList<T>", "original.GetType() != listType", "Materialize(cached.Nodes)",
                       "new Key(raw, implied, trim)", "index.Clear()", "originalMs", "replayMs", "captureMs"):
            self.assertIn(marker, ops)
        self.assertNotIn("File.", ops)
        self.assertNotIn("PropertyInfo.SetValue", ops)
        self.assertIn("ContentPatcherIncludeStructure", (MOD / "PerformanceMenu.cs").read_text())

    def test_compare_cp11_only_against_cp10(self):
        def report(scenario, run):
            r = fixture.device_report(scenario, run)
            r["requested"]["ContentPatcherIncludeOptimization"] = True
            r["requested"]["ContentPatcherIncludeStructure"] = scenario == "cp11"
            for key in ("launchAdapters", "finalAdapters"):
                r[key]["includeOptimization"] = True
                r[key]["includeAnyActive"] = True
                r[key]["includeStructure"] = scenario == "cp11"
            return r

        base = [report("cp10", f"base{i}") for i in range(3)]
        new = [report("cp11", f"new{i}") for i in range(3)]
        result = fixture.comparison.compare(base + new)
        self.assertEqual(len(result["comparisons"]), 1)
        self.assertEqual(result["comparisons"][0]["baseline_scenario"], "cp10")
        self.assertEqual(result["comparisons"][0]["scenario"], "cp11")
        new[0]["finalAdapters"]["includeStructure"] = False
        self.assertIn("CP11 adapter admission mismatch", fixture.comparison.admit(new[0]))
        base[0]["requested"]["ContentPatcherIncludeStructure"] = True
        self.assertIn("CP11 requested state mismatch", fixture.comparison.admit(base[0]))


if __name__ == "__main__":
    unittest.main()

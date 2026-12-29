import copy
import importlib.util
import json
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

def module(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / "scripts/qualification" / (name + ".py"))
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m

inventory = module("cp07_inventory")
comparison = module("cp07_compare")


def device_report(scenario="baseline", run="base1"):
    expected = comparison.SCENARIOS[scenario]
    actual = dict(zip(comparison.FIELDS, expected))
    actual["scenario"] = scenario
    return {"schema": 1, "kind": "cp07-device", "runId": run, "checkpoint": "returned-to-title",
            "complete": True, "invalidReason": None, "failures": 0, "saveLoads": 1, "workload": "both",
            "targetPacks": {"Rafseazz.RSVCP": "2.5.17", "Lemurkat.EastScarp": "3.0.9", "Lemurkat.EastScarpNPCs": "3.0.9"},
            "modIdentity": "fixture-mods", "platform": {"os": "fixture", "cpMvid": "fixture"},
            "requested": {"QualificationCacheState": "Warm", "QualificationRoute": "standard",
                          "ContentPatcherHotCache": scenario != "cp01-02-disk"},
            "scenario": scenario, "launchAdapters": dict(actual), "finalAdapters": dict(actual),
            "parsedToReadyMs": 1000, "entryToGameLaunchedMs": 500, "playWindowMs": 60000, "warps": 6,
            "frames": {"samples": 3000, "meanMs": 20, "p95MsUpper": 22, "p99MsUpper": 30},
            "memory": {"peakSampledHeap": 5000, "allocatedBytes": 10000, "cpuMs": 3000},
            "assets": {"nameSetSha256": "fixture", "truncated": False}}


class Cp07(unittest.TestCase):
    def test_real_inventory_aggregate_and_jsonc_fixture(self):
        report = json.loads((ROOT / "docs/roadmap/CP07-pack-inventory.json").read_text())
        self.assertEqual(report["kind"], "cp07-static-inventory")
        self.assertEqual(sum(p["metrics"]["patches"] for p in report["packs"]), 3554)
        self.assertEqual(sum(p["metrics"]["cp05_static_shape_candidates"] for p in report["packs"]), 363)
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            (root / "manifest.json").write_text('{"UniqueID":"fixture.cp","Version":"1","ContentPackFor":{"UniqueID":"Pathoschild.ContentPatcher"}}')
            (root / "content.json").write_text('''{
                // comment
                "Format":"2.9.1", "Changes":[
                {"Action":"Include","FromFile":"child.json"},
                {"Action":"Include","FromFile":"{{Dynamic}}.json"},
                {"Action":"Include","FromFile":"../secret.json"},
                {"Action":"EditData","Target":"Data/Test","Entries":{"a":"https://example.test/a/*literal*/"}},
                {"Action":"EditData","Target":"Data/Test","Entries":{"a":"{{Token}}"}},
                ],}''')
            (root / "child.json").write_text('{"Changes":[{"Action":"Include","FromFile":"content.json"},{"Action":"EditMap","Target":"Maps/Test"}]}')
            result = inventory.audit(root)
            m = result["metrics"]
            self.assertEqual(m["patches"], 7)
            self.assertEqual(m["cp05_static_shape_candidates"], 1)
            self.assertEqual(m["include_cycles"], 1)
            self.assertEqual(m["include_dynamic_or_nonstring"], 1)
            self.assertEqual(m["include_outside_root"], 1)
            hash1 = result["cp_components"][0]["sha256_tree"]
            (root / "child.json").write_text('{"Changes":[]}')
            self.assertNotEqual(hash1, inventory.audit(root)["cp_components"][0]["sha256_tree"])

    def test_comparison_rejects_invalid_context_and_calculates_medians(self):
        baseline = [device_report(run=f"b{i}") for i in range(3)]
        optimized = [device_report("combined", f"o{i}") for i in range(3)]
        for r in optimized:
            r["parsedToReadyMs"] = 800
        result = comparison.compare(baseline + optimized)
        self.assertEqual(len(result["comparisons"]), 1)
        self.assertEqual(result["comparisons"][0]["metrics"]["save_parsed_to_ready_ms"]["reduction_percent"], 20)
        self.assertTrue(result["comparisons"][0]["asset_name_sets_match"])
        invalid = copy.deepcopy(optimized[0])
        invalid["runId"] = "bad"
        invalid["finalAdapters"]["texture"] = False
        self.assertIn("admission mismatch", comparison.admit(invalid))
        invalid = copy.deepcopy(optimized[0])
        invalid["invalidReason"] = "changed"
        self.assertIsNotNone(comparison.admit(invalid))
        self.assertEqual(len(comparison.compare(baseline + optimized[:2])["comparisons"]), 0)
        for r in optimized:
            r["requested"]["QualificationCacheState"] = "Cold"
        self.assertEqual(len(comparison.compare(baseline + optimized)["comparisons"]), 0)
        for r in optimized:
            r["requested"]["QualificationCacheState"] = "Warm"
            r["playWindowMs"] = 90000
        self.assertEqual(len(comparison.compare(baseline + optimized)["comparisons"]), 0)

    def test_passive_opt_in_capture_and_menu(self):
        runtime = (MOD / "CpQualificationRuntime.cs").read_text()
        for marker in ("LoadStageChanged +=", "SaveParsed", "OnReturned", "Rendered +=", "AssetReady +=",
                       "Rendered -=", "AssetReady -=", "Checkpoint", "MarkChanged", "GetTotalAllocatedBytes",
                       "entryToGameLaunchedMs", "parsedToReadyMs", "launchAdapters", "finalAdapters"):
            self.assertIn(marker, runtime)
        self.assertNotIn("GameContent.Load", runtime)
        self.assertNotIn("InvalidateCache(", runtime)
        self.assertNotIn("PatchAll(", runtime)
        source = (MOD / "ModEntry.cs").read_text()
        self.assertIn("if (config.QualificationEnabled)", source)
        self.assertIn("qualification?.Stop()", source)
        self.assertIn("SameQualificationSettings", source)
        menu = (MOD / "PerformanceMenu.cs").read_text()
        for marker in ("QualificationEnabled", "QualificationCacheState", "QualificationRoute"):
            self.assertIn(marker, menu)

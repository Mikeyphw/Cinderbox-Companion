import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class GcoContracts(unittest.TestCase):
    def test_optional_and_default_off(self):
        manifest = json.loads((MOD / "manifest.json").read_text())
        self.assertIn({"UniqueID": "K4rthus.StardewGCore", "IsRequired": False}, manifest["Dependencies"])
        self.assertGreaterEqual(int(manifest["Version"].split(".")[-1]), 15)
        cfg = (MOD / "PerformanceConfig.cs").read_text()
        menu = (MOD / "PerformanceMenu.cs").read_text()
        for field in ("GCoreProfiling", "GCoreDispatchFilter", "GCoreDispatchDelegates", "GCoreLitterCap",
                      "GCoreLitterSpatial", "GCoreRoofCache"):
            self.assertIn("public bool " + field + " { get; set; }", cfg)
            self.assertIn("nameof(PerformanceConfig." + field + ")", menu)
        self.assertIn('GCoreApprovedFingerprint { get; set; } = ""', cfg)
        self.assertNotIn("StardewGCore.dll", (MOD / "CinderboxPerformance.csproj").read_text())

    def test_no_version_only_mutation_or_global_patch(self):
        runtime = (MOD / "GcoRuntime.cs").read_text()
        self.assertIn("GcoIdentity.Approved(fingerprint, config.GCoreApprovedFingerprint)", runtime)
        self.assertIn("if (!admitted)", runtime)
        self.assertIn("GcoIdentity.Empty(d.Method)", runtime)
        self.assertIn("PatchTranspiler(d.Target", runtime)
        self.assertNotIn("PatchTranspiler(d.Getter", runtime)
        self.assertNotIn("PatchAll(", runtime)
        self.assertIn("PatchTranspiler(solid!, nameof(SolidTranspiler)) && PatchTranspiler(addRoof!, nameof(RoofTranspiler))", runtime)
        self.assertIn("return __exception", runtime)
        self.assertIn("gco?.Stop()", (MOD / "ModEntry.cs").read_text())

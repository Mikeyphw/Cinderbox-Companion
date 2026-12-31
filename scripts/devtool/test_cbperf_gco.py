import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class GcoContracts(unittest.TestCase):
    def test_optional_and_active_preset(self):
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
        self.assertIn("GCoreActiveDefaultsApplied", cfg)
        self.assertIn("GCoreRoofCache = true", cfg)
        self.assertIn("GCoreExperimentalAdmission { get; set; } = true", cfg)
        self.assertIn("nameof(PerformanceConfig.GCoreExperimentalAdmission)", menu)
        self.assertIn("config.ActivateGcoDefaults(gcoManifest.Version.ToString())", (MOD / "ModEntry.cs").read_text())
        self.assertNotIn("StardewGCore.dll", (MOD / "CinderboxPerformance.csproj").read_text())

    def test_no_version_only_mutation_or_global_patch(self):
        runtime = (MOD / "GcoRuntime.cs").read_text()
        self.assertIn("GcoIdentity.Approved(fingerprint, config.GCoreApprovedFingerprint)", runtime)
        self.assertIn("if (!admitted)", runtime)
        self.assertIn("GcoIdentity.Admission(fingerprint, config.GCoreApprovedFingerprint, version, config.GCoreExperimentalAdmission)", runtime)
        self.assertIn("RoofReferencesSafe(roofField, addRoof)", runtime)
        self.assertIn("identityReviewed, admissionMode", runtime)
        self.assertIn("GcoIdentity.Empty(d.Method)", runtime)
        self.assertIn("PatchTranspiler(d.Target", runtime)
        self.assertNotIn("PatchTranspiler(d.Getter", runtime)
        self.assertNotIn("PatchAll(", runtime)
        self.assertIn("PatchTranspiler(solid!, nameof(SolidTranspiler)) && PatchTranspiler(addRoof!, nameof(RoofTranspiler))", runtime)
        self.assertIn("return __exception", runtime)
        self.assertIn("gco?.Stop()", (MOD / "ModEntry.cs").read_text())

    def test_automatic_android_reports(self):
        entry = (MOD / "ModEntry.cs").read_text()
        writer = (MOD / "GcoReportWriter.cs").read_text()
        menu = (MOD / "PerformanceMenu.cs").read_text()
        self.assertIn('ExportGcoReport(false, "game-launched")', entry)
        for event, handler in (("OneSecondUpdateTicked", "Second"), ("SaveLoaded", "Loaded"),
                               ("Saved", "Saved"), ("ReturnedToTitle", "Title")):
            self.assertIn(f"{event} += OnGcoReport{handler}", entry)
            self.assertIn(f"{event} -= OnGcoReport{handler}", entry)
        self.assertIn("Context.IsWorldReady", entry)
        self.assertIn("launchConfig.GCoreProfiling", entry)
        self.assertIn("gcoSchedule.WorldEnded()", entry)
        self.assertIn('gco-reports/gco-profile.json', menu)
        self.assertIn('File.Move(temp, destination, overwrite: true)', writer)
        self.assertIn('MaxBytes = 256 * 1024', writer)
        self.assertIn('IntervalSeconds = 60', writer)
        self.assertNotIn('File.Delete(destination)', writer)

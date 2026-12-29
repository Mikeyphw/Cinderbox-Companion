import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
PROJECT = ROOT / "bridge/CinderboxPerformance"

class PerformanceFoundation(unittest.TestCase):
    def test_manifest_and_dependency_contract(self):
        manifest = json.loads((PROJECT / "manifest.json").read_text())
        self.assertEqual(manifest["UniqueID"], "Mikeyphw.CinderboxPerformance")
        self.assertEqual(manifest["EntryDll"], "CinderboxPerformance.dll")
        project = ET.parse(PROJECT / "CinderboxPerformance.csproj")
        self.assertEqual(project.findtext(".//TargetFramework"), "net10.0")
        self.assertEqual(project.find(".//Reference").get("Private"), "false")
        self.assertNotIn("Dependencies", manifest)

    def test_diagnostic_only_adapter_contract(self):
        source = (PROJECT / "ModEntry.cs").read_text()
        registry = (PROJECT / "Compatibility.cs").read_text()
        for expected in ("Pathoschild.ContentPatcher", "spacechase0.SpaceCore",
                         "PeacefulEnd.AlternativeTextures", "Esca.FarmTypeManager",
                         "PeacefulEnd.CustomCompanions", "ultrasmooth", "purebinarysave"):
            self.assertIn(expected, registry)
        for expected in ("GameLaunched += OnLaunched", "cb_perf_status",
                         "activeAdapters = 0", "schema = 1", "CBPERF_STATUS"):
            self.assertIn(expected, source)
        for prohibited in ("PatchAll(", "Harmony.Patch", "Process.Start(", "UpdateTicked +="):
            self.assertNotIn(prohibited, source + registry)

    def test_reviewed_install_and_hosted_test(self):
        screen = (ROOT / "app/src/main/java/com/sdvsync/ui/screens/SmapiConsoleScreen.kt").read_text()
        self.assertIn('context.assets.open("cinderbox-performance.zip")', screen)
        self.assertIn('queue.enqueue(temp, "Cinderbox Performance", "local", "")', screen)
        self.assertIn('check(!queue.hasPending())', screen)
        self.assertIn('temp.delete()', screen)
        workflow = (ROOT / ".github/workflows/build.yml").read_text()
        self.assertIn("dotnet run --project bridge/CinderboxPerformance.Tests", workflow)
        self.assertIn("scripts/bridge/package_performance.py", workflow)
        self.assertIn("app/src/main/assets/cinderbox-performance.zip", workflow)

if __name__ == "__main__":
    unittest.main()

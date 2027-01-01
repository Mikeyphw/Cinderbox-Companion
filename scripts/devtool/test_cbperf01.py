import hashlib
import importlib.util
import json
import tempfile
import zipfile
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
        refs = {item.get("Include"): item.get("Private") for item in project.findall(".//Reference")}
        self.assertEqual(refs, {"StardewModdingAPI": "false", "SMAPI.Toolkit.CoreInterfaces": "false", "SMAPI.Toolkit": "false", "Newtonsoft.Json": "false", "0Harmony": "false", "Stardew Valley": "false", "StardewValley.GameData": "false", "MonoGame.Framework": "false"})
        self.assertEqual(manifest["Dependencies"], [{"UniqueID": "spacechase0.GenericModConfigMenu", "IsRequired": False}, {"UniqueID": "K4rthus.StardewGCore", "IsRequired": False}])

    def test_adapter_inventory_and_scoped_cp_contract(self):
        source = (PROJECT / "ModEntry.cs").read_text()
        registry = (PROJECT / "Compatibility.cs").read_text()
        for expected in ("Pathoschild.ContentPatcher", "spacechase0.SpaceCore",
                         "PeacefulEnd.AlternativeTextures", "Esca.FarmTypeManager",
                         "PeacefulEnd.CustomCompanions", "ultrasmooth", "purebinarysave"):
            self.assertIn(expected, registry)
        for expected in ("GameLaunched += OnLaunched", "cb_perf_status",
                         "activeAdapters = cp?.IsActive == true || evaluation?.IsActive == true || assetCache?.IsActive == true || visual?.IsActive == true || includes?.AnyActive == true || sco?.IsActive == true ? 1 : 0", "schema = 1", "CBPERF_STATUS"):
            self.assertIn(expected, source)
        # SCO's optional two-tick startup snapshot is self-unsubscribing;
        # no perpetual frame hook is permitted.
        self.assertEqual(source.count("GameLoop.UpdateTicked +="), 1)
        self.assertIn("UpdateTicked -= OnScoStartupTick", source)
        self.assertIn("if (++scoTicks < 2) return;", source)
        for prohibited in ("PatchAll(", "Harmony.Patch", "Process.Start("):
            self.assertNotIn(prohibited, source + registry)

    def test_reference_extraction_and_desktop_smapi_exclusion(self):
        spec = importlib.util.spec_from_file_location("packager", ROOT / "scripts/bridge/package_performance.py")
        package = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(package)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            refs = root / "android"
            refs.mkdir()
            archive = root / "release.zip"
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr("StardewModdingAPI.dll", b"MZandroid")
                z.writestr("smapi-internal/SMAPI.Toolkit.CoreInterfaces.dll", b"MZtoolkit")
                for name in ("SMAPI.Toolkit.dll", "Newtonsoft.Json.dll", "0Harmony.dll"):
                    z.writestr("smapi-internal/" + name, b"MZreference")
                z.writestr("smapi-internal/Other.dll", b"MZunused")
                z.writestr("smapi-internal/Mono.Cecil.dll", b"MZcecil")
                z.writestr("smapi-internal/MonoMod.Core.dll", b"MZcore")
            package.collect_android_references([archive], refs)
            self.assertEqual({p.name for p in refs.iterdir()}, set(package.ANDROID_REFS))
            self.assertEqual((refs / "SMAPI.Toolkit.CoreInterfaces.dll").read_bytes(), b"MZtoolkit")
            package.collect_harmony_test_references([archive], refs)
            self.assertEqual({p.name for p in refs.iterdir()}, set(package.ANDROID_REFS) | {"Mono.Cecil.dll", "MonoMod.Core.dll"})
            with self.assertRaises(SystemExit):
                package.collect_harmony_test_references([archive, archive], refs)
            with self.assertRaises(SystemExit):
                package.collect_android_references([archive, archive], refs)
            missing = root / "missing.zip"
            with zipfile.ZipFile(missing, "w") as z:
                z.writestr("StardewModdingAPI.dll", b"MZandroid")
            with self.assertRaisesRegex(SystemExit, "SMAPI.Toolkit.CoreInterfaces.dll"):
                package.collect_android_references([missing], refs)
            game = root / "linux-x64" / "game"
            game.mkdir(parents=True)
            out = root / "general"
            out.mkdir()
            self.assertEqual(set(package.GAME_REFS), {"Stardew Valley.dll", "StardewValley.GameData.dll", "MonoGame.Framework.dll"})
            package.GAME_REFS = {name: hashlib.sha256(b"MZgame").hexdigest() for name in package.GAME_REFS}
            for name in package.GAME_REFS:
                (game / name).write_bytes(b"MZgame")
            (game / "StardewModdingAPI.dll").write_bytes(b"MZdesktop")
            package.collect_game_references(root, out)
            self.assertEqual({p.name for p in out.iterdir()}, set(package.GAME_REFS))
            (game / "MonoGame.Framework.dll").write_bytes(b"modified")
            with self.assertRaisesRegex(SystemExit, "SHA-256"):
                package.collect_game_references(root, out)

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


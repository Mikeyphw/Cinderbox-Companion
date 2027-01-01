import unittest
from pathlib import Path
import json

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class Gmcm(unittest.TestCase):
    def test_optional_in_game_registration(self):
        manifest = json.loads((MOD / "manifest.json").read_text())
        self.assertEqual(manifest["Dependencies"], [{"UniqueID": "spacechase0.GenericModConfigMenu", "IsRequired": False}, {"UniqueID": "K4rthus.StardewGCore", "IsRequired": False}])
        menu = (MOD / "PerformanceMenu.cs").read_text()
        self.assertIn("titleScreenOnly: false", menu)
        self.assertIn('allowedValues: ["Off", "Profile", "Replay"]', menu)
        for option in ("Mode", "HotCache", "Expressions", "PatchEvaluation", "AssetCache", "TexturePatches", "MapPatches"):
            self.assertIn("nameof(PerformanceConfig.ContentPatcher" + option + ")", menu)
        self.assertIn("GMCM", menu)
        self.assertNotIn("GenericModConfigMenu.dll", (MOD / "CinderboxPerformance.csproj").read_text())
        source = (MOD / "ModEntry.cs").read_text()
        self.assertIn('GetApi<IGenericModConfigMenuApi>("spacechase0.GenericModConfigMenu")', source)
        self.assertIn("RegisterConfigMenu();", source)
        self.assertIn("configMenu?.Unregister(ModManifest)", source)

    def test_save_boundary_and_restart(self):
        source = (MOD / "ModEntry.cs").read_text()
        save = source.split("private void SaveMenuConfig", 1)[1].split("private string MenuStatus", 1)[0]
        self.assertLess(save.index("Helper.WriteConfig(requested)"), save.index("config = requested.Copy()"))
        self.assertIn("cp.SetMode(ParseMode(config.ContentPatcherMode))", save)
        self.assertIn("cp.SetHotCache(config.ContentPatcherHotCache)", save)
        self.assertNotIn(".Install(", save)
        self.assertNotIn(".Stop(", save)
        self.assertIn("launchConfig.SameRestartOptions(config)", source)


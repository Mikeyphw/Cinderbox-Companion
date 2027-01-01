from pathlib import Path
import unittest
import json

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class CpFoundation(unittest.TestCase):
    def test_version_and_scope(self):
        runtime = (MOD / "CpRuntime.cs").read_text()
        for marker in ("2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4",
                       "TryReloadContent", "AttemptLoad", "DeserializeObject",
                       "scope == 0", "type != runtime.model", "JsonConvert.DefaultSettings != null",
                       "HasForeignOwner", "ScopeFinalizer", "return __exception"):
            self.assertIn(marker, runtime)
        self.assertNotIn("MakeGenericMethod(", runtime)
        self.assertNotIn("PatchAll(", runtime)
        self.assertIn('ContentPatcherMode { get; set; } = "Profile"', (MOD / "PerformanceConfig.cs").read_text())

    def test_cache_admission_and_replay(self):
        runtime = (MOD / "CpRuntime.cs").read_text()
        cache = (MOD / "CpTokenCache.cs").read_text()
        for marker in ("JsonConvert.SerializeObject(__result, type, settings)",
                       "JsonConvert.SerializeObject(replay, type, settings)",
                       "CpTokenCache.Key(identity, value)",
                       "return false;", "mode != CpMode.Replay"):
            self.assertIn(marker, runtime)
        for marker in ("SHA256.HashData", "CryptographicOperations.FixedTimeEquals", "MaxEntryBytes",
                       "DiskBudget", "EntryBudget", "DuplicatePropertyNameHandling.Error",
                       "File.Move(temp, path, overwrite: true)", "StrictUtf8", "NodeBudget"):
            self.assertIn(marker, cache)
        self.assertNotIn("File.WriteAllText", cache)
        self.assertEqual(cache.count("ex is InvalidDataException or IOException"), 2)

    def test_commands_and_packaging(self):
        source = (MOD / "ModEntry.cs").read_text()
        self.assertIn("cb_cp_status", source)
        self.assertIn("cb_cp_mode", source)
        manifest = json.loads((MOD / "manifest.json").read_text())
        self.assertRegex(manifest["Version"], r"^0\.13\.0-alpha\.\d+$")
        self.assertGreaterEqual(int(manifest["Version"].rsplit(".", 1)[1]), 13)
        packager = (ROOT / "scripts/bridge/package_performance.py").read_text()
        self.assertIn("CinderboxPerformance.CPTests", packager)
        self.assertIn("for path in (PROJECT / 'manifest.json', dll)", packager)

if __name__ == "__main__":
    unittest.main()

import pathlib
import unittest

MOD = pathlib.Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"


class Alpha10Contracts(unittest.TestCase):
    def test_exact_enum_namespace(self):
        source = (MOD / "CpIncludeRuntime.cs").read_text()
        self.assertIn('actionEnum = need("Conditions.PatchType")', source)
        self.assertNotIn('need("Constants.PatchType")', source)
        self.assertIn('need("Conditions.ConditionType")', source)
        self.assertIn("PatchEnumName", source)
        self.assertIn("Unpatch(tokenUses)", source)

    def test_interop_is_bounded_and_native_fallback(self):
        source = (MOD / "SvoInteropRuntime.cs").read_text()
        self.assertIn("5ade411f-da4e-4156-a64f-688dab7f192f", source)
        self.assertIn("SvoRuntime.PbsMvid", source)
        self.assertIn("RuntimeHelpers.PrepareMethod(handle)", source)
        ledger = (MOD / "SvoJitLedger.cs").read_text()
        self.assertIn("capacity = 4096", ledger)
        self.assertIn("entries.Count >= capacity", ledger)
        self.assertIn("!method.Module.Assembly.IsCollectible", ledger)
        self.assertIn("HarmonyPatchType.All, Owner", source)
        self.assertNotIn("ScheduleBackgroundDeserialize", source)
        self.assertNotIn("IsMobileOrEmulated", source)
        self.assertNotIn("WriteConfig", source)

    def test_title_serializer_warmup(self):
        source = (MOD / "SvoSerializerWarmup.cs").read_text()
        for required in ("titleScreenGameMode", "gameMode() == titleMode",
                         "typeof(XmlSerializationReader)", "PrepareSpeculative",
                         "pending.RemoveFirst", "Limit = 768", "budget.Observe"):
            self.assertIn(required, source)
        for unsafe in ("Task.Run", ".Deserialize(", "new XmlSerializer(", "IsMobileOrEmulated"):
            self.assertNotIn(unsafe, source)

    def test_qualified_cp_arbitration(self):
        source = (MOD / "SvoInteropRuntime.cs").read_text()
        self.assertIn("matches.Length != 7", source)
        self.assertIn("CpEvaluation.Owns(original, id)", source)
        self.assertIn("return instance.Patch(original, prefix, postfix, transpiler, finalizer)", source)

    def test_snapshot_and_preload_observation(self):
        source = (MOD / "SvoRuntime.cs").read_text()
        for required in ("MobileCompatibilityMode", "EnableHoverPreload",
                         "PreloadedCount", "AssetsInvalidated += r.OnInvalidated",
                         "AssetsInvalidated -= OnInvalidated", "loadInvalidationStart"):
            self.assertIn(required, source)
        fence = (MOD / "SvoSnapshotFence.cs").read_text()
        self.assertIn("ConcurrentDictionary<,>", fence)
        self.assertIn("lane.Reset()", fence)
        self.assertIn("published != Interlocked.Read(ref r.generation)", fence)
        self.assertIn("snapshotFence?.Invalidate()", source)
        self.assertNotIn("File.Delete", fence)
        self.assertNotIn("ref bool __result", fence)
        self.assertNotIn("File.Delete", source)

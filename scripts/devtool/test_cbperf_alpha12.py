import pathlib
import unittest

MOD = pathlib.Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"

class Alpha12Contracts(unittest.TestCase):
    def test_live_snapshot_memo(self):
        code = (MOD / "ScoValueRuntime.cs").read_text()
        for needle in ('ManualValueProvider', 'ReferenceEquals(__0, r.empty)', 'cache.TryGet(provider, version',
                       'r.snapshot!(r.provider!(__instance)!)', 'scope = __state', 'AnyForeign(r.guards, Owner)'):
            self.assertIn(needle, code)
        self.assertIn('ConditionMemoEligible', (MOD / "CpEvaluationOps.cs").read_text())
    def test_fresh_graph_attachment(self):
        code = (MOD / "ScoGraphRuntime.cs").read_text()
        for needle in ('GraphConstructionScope', 'Expression.ArrayIndex', 'Expression.Call', 'conditionArray'):
            self.assertIn(needle, code)
        self.assertNotIn('MemberwiseClone', code)
    def test_native_save_adapters(self):
        self.assertIn('TryTakeAssembly', (MOD / 'SvoSerializerWarmup.cs').read_text())
        self.assertIn('pendingAssemblies', (MOD / 'SvoSerializerRegistration.cs').read_text())
        self.assertIn('NativeShape', (MOD / 'SvoGeneratedReaderRuntime.cs').read_text())
        self.assertIn('ForeignTranspiler', (MOD / 'SvoWorldRuntime.cs').read_text())
        fence = (MOD / 'SvoSnapshotFence.cs').read_text()
        self.assertIn('mapStateMismatch', fence)
        self.assertIn('published != __state', fence)
        self.assertNotIn('File.Delete', fence)
    def test_report_coalescing(self):
        code = (MOD / 'CpDetailedProfiler.cs').read_text()
        self.assertIn('pendingLoaded = true', code)
        self.assertIn('Checkpoint("after-day-start")', code)
        self.assertIn('OnInitialTick', code)

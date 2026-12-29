from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / 'bridge/CinderboxPerformance'

class Cp0809(unittest.TestCase):
    def test_features_are_independent_and_observer_does_not_own_optimization(self):
        entry = (MOD / 'ModEntry.cs').read_text()
        self.assertNotIn('bool overlap =', entry)
        self.assertIn('bool finalAssetOverlap = hints.Contains("purebinarysave")', entry)
        for path in ['CpRuntime.cs', 'CpEvaluation.cs', 'CpAssetRuntime.cs', 'CpVisualRuntime.cs']:
            self.assertIn('CpHookOwnership.HasForeign', (MOD / path).read_text())
        guard = (MOD / 'CpHookOwnership.cs').read_text()
        self.assertIn('method.DeclaringType == typeof(CpDetailedProfiler)', guard)
        self.assertIn('catch { return true; }', guard)

    def test_profiler_passive_and_bounded(self):
        source = (MOD / 'CpDetailedProfiler.cs').read_text()
        for marker in ['!m.IsGenericMethod', 'PinnedSmapi()', 'GetInvocationList().Length != 1',
                       'return __exception;', 'HandlerLimit = 1024', 'ambiguous.Contains',
                       'CpProfileMetrics', 'after-day-start', 'RefreshHandlers()', 'ApplyEdits',
                       'TryApplyMapPatch', 'LoadSourceImage', 'AssetReady +=', 'AssetsInvalidated +=']:
            self.assertIn(marker, source)
        for prohibited in ['PatchAll(', 'MakeGenericMethod(', 'MakeGenericType(', 'SetValue(', 'InvalidateCache(', 'ModContent.Load']:
            self.assertNotIn(prohibited, source)
        self.assertIn('DetailedProfilingEnabled { get; set; }', (MOD / 'PerformanceConfig.cs').read_text())
        self.assertIn('CP09 instrumentation enabled; use separate CP07 baseline runs', (MOD / 'ModEntry.cs').read_text())

if __name__ == '__main__':
    unittest.main()

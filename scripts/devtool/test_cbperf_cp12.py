from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / 'bridge/CinderboxPerformance'

class Cp12(unittest.TestCase):
    def test_isolated_replay_and_verified_admission(self):
        runtime = (MOD / 'CpRuntime.cs').read_text()
        for marker in ('__state.Include && runtime.adaptive.TryGet',
                       'runtime.adaptive.ShouldQualify(__state.Key,',
                       'runtime.adaptive.Reject(__state.Key)',
                       'adaptiveConfigured = adaptiveEnabled && cp.ManifestModule.ModuleVersionId == SupportedMvid',
                       'CpJsonAdmission.ExactModelParity(baseline, replay, type, settings)',
                       'adaptive.Promote(key, candidate)', 'CP-token-v3'):
            self.assertIn(marker, runtime)
        self.assertLess(runtime.index('runtime.cache.TryRead(__state.Key'), runtime.index('runtime.adaptive.ShouldQualify'))
        self.assertLess(runtime.index('CpJsonAdmission.ExactModelParity(baseline, replay, type, settings)'), runtime.index('adaptive.Promote(key, candidate)'))
        tape = (MOD / 'CpReplayTape.cs').read_text()
        self.assertIn('private readonly Event[] events', tape)
        self.assertIn('new Reader(events)', tape)
        self.assertIn('depth > 64', tape)
        cache = (MOD / 'CpAdaptiveReplayCache.cs').read_text()
        for marker in ('maxEntries = 1024', 'maxBytes = 24L * 1024 * 1024', 'historyLimit = 4096', '4L * 1024 * 1024', 'history.Clear()', 'lru.Last'):
            self.assertIn(marker, cache)
        self.assertNotIn('File.', cache)

    def test_opt_in_and_qualification(self):
        cfg = (MOD / 'PerformanceConfig.cs').read_text()
        self.assertIn('ContentPatcherAdaptiveReplay { get; set; }', cfg)
        self.assertIn('? "cp12" : "custom"', cfg)
        self.assertIn('ContentPatcherAdaptiveReplay == other.ContentPatcherAdaptiveReplay', cfg)
        self.assertIn('cp12', (ROOT / 'scripts/qualification/cp07_compare.py').read_text())
        self.assertIn('Cp12Tests.Run()', (ROOT / 'bridge/CinderboxPerformance.CPTests/Program.cs').read_text())

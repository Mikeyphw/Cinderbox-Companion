from pathlib import Path
import unittest

MOD = Path(__file__).resolve().parents[2] / 'bridge/CinderboxPerformance'

class CpHotfixes(unittest.TestCase):
    def test_lexical_frequency_and_delegate_contract(self):
        source = (MOD / 'CpIncludeStructure.cs').read_text()
        for marker in ('HistoryLimit = 8192', 'HistoryBudget = 4L * 1024 * 1024', 'firstSeen++; Remember(key, false, nativeTicks); return;', 'repeatSeen++', 'entryLimit * 2', 'byteLimit * 2', 'IsDynamicCodeCompiled', '.Compile()', 'makeSingle(', 'buildParts(node.Parts)', 'history.Clear()'):
            self.assertIn(marker, source)
        for forbidden in ('literalCtor.Invoke', 'tokenCtor.Invoke', 'inputCtor.Invoke', 'result.SetValue', 'textProp.GetValue'):
            self.assertNotIn(forbidden, source)
        self.assertIn('CheckOriginal', (MOD / 'CpIncludeRuntime.cs').read_text())

    def test_tape_economics_and_exact_parity(self):
        source = (MOD / 'CpAdaptiveReplayCache.cs').read_text()
        for marker in ('AdmissionBudgetTicks', 'spentAdmissionTicks >= AdmissionBudgetTicks', 'average >= ExpensiveReadTicks ? 2 : average >= CheapReadTicks ? 3 : 5', 'Attempted = true', 'deferredCheap', 'deferredBudget'):
            self.assertIn(marker, source)
        parity = (MOD / 'CpJsonAdmission.cs').read_text()
        self.assertIn('JsonConvert.SerializeObject(baseline, type, settings)', parity)
        self.assertIn('expected.AsSpan(offset, value.Length).SequenceEqual(value)', parity)
        self.assertIn('offset == expected.Length', parity)
        runtime = (MOD / 'CpRuntime.cs').read_text()
        self.assertIn('CpJsonAdmission.ExactModelParity(baseline, replay, type, settings)', runtime)
        self.assertIn('CP-token-v3', runtime)

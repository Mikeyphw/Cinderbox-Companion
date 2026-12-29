from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "bridge/CinderboxPerformance"

class CpEvaluation(unittest.TestCase):
    def test_independent_exact_build_admission(self):
        adapter = (MOD / "CpEvaluation.cs").read_text()
        config = (MOD / "PerformanceConfig.cs").read_text()
        for marker in ("2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4",
                       "SupportedMvid", "HasForeignOwner", "IL pattern mismatch", "HarmonyPatchType.All, Owner",
                       "condition-predicate", "token-join", "pending-index", "loader-filter"):
            self.assertIn(marker, adapter)
        for marker in ("public bool ContentPatcherExpressions { get; set; }",
                       "public bool ContentPatcherPatchEvaluation { get; set; }"):
            self.assertIn(marker, config)
        self.assertNotIn("PatchAll(", adapter)
        self.assertIn("cb_cp_eval", (MOD / "ModEntry.cs").read_text())

    def test_qualified_scoped_edits(self):
        transform = (MOD / "CpEvaluationTransforms.cs").read_text()
        ops = (MOD / "CpEvaluationOps.cs").read_text()
        for marker in ("matches.Count != 1", "matches.Length != 1", "c.labels.Count == 0", "c.blocks.Count == 0",
                       'field.Name != "PendingPatches"', "locals[index].LocalType"):
            self.assertIn(marker, transform)
        for marker in ("ConditionalWeakTable", "Length: >= 32 and <= 131072", "Get(condition).Contains(value)",
                       "predicate(patch) && patch is TLoad", "string.Join", "new HashSet<T>(array)"):
            self.assertIn(marker, ops)
        self.assertNotIn("GetValues(", ops)

if __name__ == "__main__":
    unittest.main()

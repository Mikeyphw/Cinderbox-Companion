import pathlib
import unittest

MOD = pathlib.Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"

class Alpha13Contracts(unittest.TestCase):
    def test_scope_replay_and_capacity(self):
        p = (MOD / "ScoFlatIncludePlan.cs").read_text()
        self.assertIn("scope?.Replay", p)
        self.assertIn("direct.Inputs.AsSpan().SequenceEqual(input)", p)
        self.assertIn("sco-flat-include-v1|", p)
        self.assertIn("sco-flat-include-tree-v1|", p)
        self.assertIn("tree.Replay = null", p)
        self.assertIn("partialTrees", p)
        self.assertIn("adaptiveMaxEntries", (MOD / "ScoCompiler.cs").read_text())
    def test_ownership_and_context(self):
        p = (MOD / "CpHookOwnership.cs").read_text()
        self.assertIn("CompatibleMutation(method, owner", p)
        self.assertIn('target.Name != "AddAliasTokenName"', p)
        self.assertIn("HasNewTokens", (MOD / "ScoContextFastRuntime.cs").read_text())
        self.assertIn("deps.Contains(name)", (MOD / "ScoContextFastRuntime.cs").read_text())
        self.assertIn("InspectNormalizer", (MOD / "ScoStaticRuntime.cs").read_text())
        self.assertIn("normalizedSets", (MOD / "ScoStaticRuntime.cs").read_text())
    def test_image_and_snapshot_lanes(self):
        p = (MOD / "ScoRawImageRuntime.cs").read_text()
        self.assertIn("raw.Clone()", p)
        self.assertIn("__state.Generation != r.generation", p)
        self.assertIn("__args[4] != null", p)
        self.assertIn("24L * 1024 * 1024", p)
        p = (MOD / "SvoSnapshotFence.cs").read_text()
        self.assertIn("FileHash(path) == expected", p)
        self.assertIn("mapProofs.TryRemove", p)
        self.assertNotIn("File.Delete", p)
        p = (MOD / "SvoInteropRuntime.cs").read_text()
        self.assertIn("ModTokenContext_Constructor_Postfix", p)
        self.assertIn("cpDecisions", p)

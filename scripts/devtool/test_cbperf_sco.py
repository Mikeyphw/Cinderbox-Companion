from pathlib import Path
import unittest

MOD = Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"

class ScoSource(unittest.TestCase):
    def test_scope_and_coexistence(self):
        source = (MOD / "ScoRuntime.cs").read_text()
        entry = (MOD / "ModEntry.cs").read_text()
        cp = (MOD / "CpRuntime.cs").read_text()
        self.assertLess(entry.index("ScoRuntime.Install"), entry.index("GameLaunched += OnLaunched"))
        self.assertIn("GetInterfaceMap(typeof(IContentPackHelper))", source)
        self.assertIn("!string.Equals(linked.ModID, CpId", source)
        self.assertIn("original.ReadJsonFile<TModel>(path)", source)
        self.assertIn("original.Load<T>(relativePath)", source)
        self.assertIn("original.WriteJsonFile(path, data)", source)
        self.assertIn("semanticTransformsApplied = 0", source)
        self.assertIn("UseStandaloneSource", source)
        self.assertIn("ReleaseStandaloneSource", entry)
        self.assertIn("SetSourceAdapter(cp != null)", entry)
        self.assertNotIn("StreamReader", source)
        self.assertNotIn("File.ReadAllText", source)
        self.assertIn("ScoRuntime.ObserveJson(value, type)", cp)
        self.assertIn("if (runtime.mode != CpMode.Replay)", cp)
        self.assertIn("ScoRuntime.Qualify", cp)
        self.assertIn("scope == 0 && (runtime.mode == CpMode.Replay", cp)

    def test_compaction_and_admission_scope(self):
        source = (MOD / "ScoCompiledReplay.cs").read_text()
        self.assertIn("CpJsonAdmission.ExactModelParity", source)
        self.assertIn("observed.TryGet(key", source)
        self.assertIn("LargeCandidate(source)", source)
        self.assertIn("ScoCompiler.Compact(source)", source)
        self.assertIn("disk.TryReadRejection", source)
        self.assertIn("CpTokenCache.Key", source)
        self.assertIn("source.Length * 3L / 4L", source)
        self.assertIn("64L * 1024 * 1024", source)
        self.assertNotIn("File.WriteAllText", source)
        config = (MOD / "PerformanceConfig.cs").read_text()
        self.assertIn("public bool SmartContentOptimizer { get; set; }", config)
        self.assertIn("SmartContentOptimizerReplay == other.SmartContentOptimizerReplay", config)

    def test_physical_hotfix_contracts(self):
        runtime = (MOD / "ScoRuntime.cs").read_text()
        compiler = (MOD / "ScoCompiler.cs").read_text()
        scope = (MOD / "ScoScopeGraph.cs").read_text()
        cp = (MOD / "CpRuntime.cs").read_text()
        replay = (MOD / "ScoCompiledReplay.cs").read_text()
        read = runtime[runtime.index("private T Read<T>"):runtime.index("private void StartWorker")]
        self.assertIn("work.Offer", read)
        self.assertNotIn("cache.Get", read)
        self.assertNotIn("File.", read)
        self.assertNotIn("budgetTicks", runtime)
        self.assertIn("File.WriteAllText", runtime[runtime.index("private void WriteSnapshot"):])
        self.assertIn('new JObject { ["plan"] = payload }', compiler)
        self.assertIn("publicationFailures", compiler)
        self.assertIn("ScoCompiledReplay.SharedKey(__state.Key)", cp)
        self.assertLess(cp.index("runtime.adaptive.TryGet"), cp.index("if (!fromHot && __state.ScoKey"))
        self.assertIn("!attemptedTape", cp)
        self.assertIn("ScoRuntime.ExitInclude", cp)
        self.assertIn("CpReplayTape.Create", replay)
        self.assertIn("Scope.SummaryOnly()", runtime)
        self.assertIn("ordered-dynamic", scope)
        self.assertIn("opaque-alias", scope)
        self.assertIn("local.Contains(target)", scope)

if __name__ == "__main__":
    unittest.main()

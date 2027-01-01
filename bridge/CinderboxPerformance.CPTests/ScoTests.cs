using CinderboxPerformance;
internal static class ScoTests
{
    private interface IFakePatch
    {
        IFakePatch? ParentPatch { get; }
        string? FromAsset { get; }
        int[] IndexPath { get; }
    }
    private class LexFixture(string name) { internal readonly string Name = name; }
    private sealed class TokenFixture(string name, params LexFixture[] children) : LexFixture(name)
    { internal LexFixture[] Children = children; }
    private sealed record FakePatch(IFakePatch? ParentPatch, string? FromAsset, int[] IndexPath) : IFakePatch;
    static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run(string directory)
    {
        const string source = """
        {"Format":"2.9.0","ConfigSchema":{"Enabled":{"Default":true}},"Changes":[
          {"Action":"Include","FromFile":"assets/file.json","When":{"Enabled":true}},
          {"Action":"Include","FromFile":"assets/file.json","LocalTokens":{"Variant":"B"}},
          {"Action":"Include","FromFile":"assets/{{Season}}.json"},
          {"Action":"EditData","Target":"Data/Objects","Entries":{"a":"{{Random:a,a,b}}"}},
          {"Action":"EditData","Target":"Data/Objects","Entries":{"b":null}},
          {"Action":"Load","Target":"Portraits/{{ModId}}","FromFile":"assets/a.png","When":{"HasMod":"a.b"}},
          {"Action":"FutureAction","Target":"unknown"}
        ]}
        """;
        var plan = ScoCompiler.Compile(source, true)!;
        Check(plan.Format == "2.9.0" && plan.OrderedPatches.Length == 7 &&
            plan.OrderedPatches[0].LiteralInclude == "assets/file.json" && plan.OrderedPatches[6].Ordinal == 6,
            "ordered format-aware IR");
        Check(plan.Patches == 7 && plan.Includes == 3 && plan.DynamicIncludes == 1, "ordered include analysis");
        Check(plan.LiteralIncludes.Length == 2 && plan.LiteralIncludes[0] == plan.LiteralIncludes[1], "repeated Includes not deduplicated");
        Check(plan.ConfigCandidates == 1 && plan.LocalScopes == 1 && plan.HasModCandidates == 1 && plan.OpaqueTokens >= 2, "scopes, opaque and config candidates");
        Check(plan.ConstantCandidates == 1 && plan.ConsolidationCandidates == 1 && plan.UnknownActions == 1, "candidate counts only");
        Check(ScoCompiler.Compile(source, false) == null, "reject invalid include root");
        Check(ScoCompiler.Compile("{\"Changes\":[],\"Changes\":[]}", false) == null, "duplicate property refuses");
        Check(!ScoCompiler.IsLiteralRelative("../bad.json") && !ScoCompiler.IsLiteralRelative("C:/bad.json"), "path confinement");
        var cache = new ScoPlanCache(Path.Combine(directory, "sco-fixture"));
        Check(cache.Get("runtime", source, true)?.Patches == 7, "initial analysis");
        Check(cache.Get("runtime", source, true)?.Patches == 7, "frequency admission");
        var reopened = new ScoPlanCache(Path.Combine(directory, "sco-fixture"));
        Check(reopened.Get("runtime", source, true)?.Patches == 7, "persistent cache replay");
        Check(reopened.Get("runtime", source.Replace("FutureAction", "Include"), true)?.Includes == 4, "edited source invalidation");
        var graph = ScoIncludeGraph.Analyze(new Dictionary<string, ScoCompiler.Plan>
        {
            ["pack|content.json"] = plan,
            ["pack|assets/file.json"] = plan with { LiteralIncludes = ["content.json"] }
        });
        Check(graph.CyclicEdges == 1 && graph.RepeatedEdges == 1, "literal graph cycle and repeated occurrences");
        var settings = new Newtonsoft.Json.JsonSerializerSettings();
        string padded = "{\"Changes\":[" + new string(' ', 20000) + "]}";
        var baseline = Newtonsoft.Json.JsonConvert.DeserializeObject<Newtonsoft.Json.Linq.JObject>(padded, settings)!;
        string compiledKey = ScoCompiledReplay.Key("fixture", padded);
        var replay = new ScoCompiledReplay(Path.Combine(directory, "sco-compiled-fixture"));
        replay.Qualify(compiledKey, padded, baseline.GetType(), settings, baseline);
        Check(!replay.TryReplay(compiledKey, baseline.GetType(), settings, out _), "first observation does not admit");
        replay.Qualify(compiledKey, padded, baseline.GetType(), settings, baseline);
        Check(replay.TryReplay(compiledKey, baseline.GetType(), settings, out var compact) &&
            Newtonsoft.Json.Linq.JToken.DeepEquals(baseline, (Newtonsoft.Json.Linq.JToken)compact!), "native-model preserving compiled replay");
        Check(!replay.TryReplay(ScoCompiledReplay.Key("fixture-changed", padded), baseline.GetType(), settings, out _), "runtime key change");
        const string lexical = """
        { /* block */ "Changes": [ { "When": {}, "LocalTokens": {}, "Entries": {
          "date": "2025-01-01T00:00:00Z", "numeric": 1.000e+02, "esc": "\u0061", // line
          "next": "a b", }, }, ], }
        """;
        string lexicalCompact = ScoCompiler.Compact(lexical)!;
        Check(lexicalCompact.Contains("1.000e+02") && lexicalCompact.Contains("\\u0061") &&
            lexicalCompact.Contains("\"When\":{}") && lexicalCompact.Contains("\"LocalTokens\":{}") &&
            lexicalCompact.Contains("// line") && lexicalCompact.Contains("/* block */"), "lexical content preserved");
        Check(ScoCompiler.TryDocument(lexicalCompact, out var parsed) && parsed != null, "JSONC trailing comma support");
        Check(ScoCompiler.Compact("{'Changes':[]}") == null, "nonstandard syntax bypass");
        Check(ScoCompiler.Compile("{\"Format\":\"future\",\"Changes\":[{}]}", true)?.Legacy == 1, "unknown format opaque");
        var recent = new ScoRecent<string>(2, 5);
        recent.Put("a", "a", 2); recent.Put("b", "b", 2);
        Check(recent.TryGet("a", out _), "recent read");
        recent.Put("c", "c", 2);
        Check(!recent.TryGet("b", out _) && recent.TryGet("a", out _), "cold eviction");
        var persisted = new ScoCompiledReplay(Path.Combine(directory, "sco-compiled-fixture"));
        Check(persisted.TryReplay(compiledKey, baseline.GetType(), settings, out _), "persistent qualified replay");
        Check(replay.TryReplay(compiledKey, baseline.GetType(), settings, out var fresh) && !ReferenceEquals(fresh, compact), "fresh native models");
        Check(ScoCompiledReplay.LargeCandidate(new string(' ', ScoCompiledReplay.FirstUseChars)) &&
            !ScoCompiledReplay.LargeCandidate(new string('x', ScoCompiledReplay.FirstUseChars)) &&
            !ScoCompiledReplay.LargeCandidate(padded), "large first-use adaptive admission");
        // HF01: admission priority, deduplication, queue caps and recovery.
        var queue = new ScoAnalysisQueue(2, 5000);
        Check(queue.Offer("pack|one", "runtime", "a", false, 0), "queue first");
        Check(queue.Offer("pack|one", "runtime", "b", false, 0), "replace edited source");
        Check(queue.Offer("pack|two", "runtime", "c", false, 0), "queue second");
        Check(queue.Offer("pack|content.json", "runtime", "root", true, 0), "root evicts cheap work");
        Check(queue.TryTake(out var prioritized) && prioritized!.Root, "prioritize root");
        Check(queue.TryTake(out var queued) && queued!.Source != "a", "no stale queued revision");
        Check(!queue.TryTake(out _), "bounded queue drained");
        queue.Close();
        Check(!queue.Offer("a", "r", "x", false, 0), "closed queue rejects work");
        // HF02: verify actual persisted bytes and a new process-equivalent cache instance.
        string diskDir = Path.Combine(directory, "sco-plan-publish");
        var publisher = new ScoPlanCache(diskDir);
        Check(publisher.Get("r", "{\"Changes\":[{\"Action\":\"Include\",\"FromFile\":\"child.json\"}]}", false) != null,
            "small Include published on first observation");
        Check(Directory.EnumerateFiles(diskDir, "*.cpt").Count() == 1, "real persistent artifact");
        var restart = new ScoPlanCache(diskDir);
        Check(restart.Get("r", "{\"Changes\":[{\"Action\":\"Include\",\"FromFile\":\"child.json\"}]}", false)?.Scope != null,
            "typed scope data restored after reopen");
        // SCO05/06: identical Include targets remain distinct with local binding
        // candidates; ordered definitions and alias chains never resolve values.
        const string scopedRoot = """
        {"Format":"2.9.0","AliasTokenNames":{"Alias":"ConfigValue","LoopA":"LoopB","LoopB":"LoopA"},
         "ConfigSchema":{"ConfigValue":{"Default":"x"}},
         "DynamicTokens":[{"Name":"Choice","Value":"x"},{"Name":"Choice","Value":"{{Choice}}"}],
         "Changes":[
           {"Action":"Include","FromFile":"child.json","LocalTokens":{"Variant":"A"},"When":{"Alias":"x"}},
           {"Action":"Include","FromFile":"child.json","LocalTokens":{"Variant":"B"},"When":{"Alias":"x"}},
           {"Action":"EditData","Target":"{{Variant}}","Entries":{"x":"{{Choice}}","y":"{{LoopA}}"}}
        ]}
        """;
        const string scopedChild = """
        {"Changes":[{"Action":"EditData","Target":"{{Variant}}","Entries":{"a":"{{Variant}}"}},
        {"Action":"Include","FromFile":"child.json"}]}
        """;
        var rootPlan = ScoCompiler.Compile(scopedRoot, true)!;
        var childPlan = ScoCompiler.Compile(scopedChild, false)!;
        Check(rootPlan.Scope.AliasBindings == 2 && rootPlan.Scope.AliasCycles == 1 &&
            rootPlan.Scope.DefinitionEdges >= 3, "alias chain, cycle and ordered definitions");
        Check(rootPlan.Scope.Scopes.Single(x => x.Kind == "patch" && x.Ordinal == 2).Uses
            .Any(x => x.Name == "Variant" && x.Kind == "unresolved"), "local names cannot leak between patches");
        var scopedGraph = ScoIncludeGraph.Analyze(new Dictionary<string, ScoCompiler.Plan>
        {
            ["pack|content.json"] = rootPlan, ["pack|child.json"] = childPlan
        });
        Check(scopedGraph.CyclicEdges == 1 && scopedGraph.RepeatedEdges == 1 &&
            scopedGraph.ScopedOccurrences >= 2 && scopedGraph.InheritedBindings >= 2,
            "recursive graph preserves repeated context-specific occurrences");
        Check(ScoCompiledReplay.SharedKey("cp-key") != ScoCompiledReplay.SharedKey("other-key"), "shared source key isolation");
        // Audit: a reopen test must prove a disk hit, not a recompilation.
        Check(restart.Statistics.DiskHits == 1 && restart.Statistics.Stores == 0,
            "reopen consumes actual persisted plan");
        string blocked = Path.Combine(directory, "sco-blocked-path");
        File.WriteAllText(blocked, "not a directory");
        var unavailable = new ScoPlanCache(blocked);
        Check(unavailable.Get("r", "{\"Changes\":[]}", false) != null &&
            unavailable.Statistics.PublicationFailures == 1, "storage failure remains observable and nonfatal");

        // CP 2.9.1 property and scope rules, including local definitions and
        // Target/FromFile using inherited context only.
        const string fieldScopes = """
        {"Format":"2.9.0","AliasTokenNames":{"One":"Two","Two":"ConfigValue"},
        "ConfigSchema":{"ConfigValue":{"Default":"x"}},"Changes":[
            {"Action":"Include","FromFile":"{{Variant}}.json","LocalTokens":{"Variant":"{{Sibling}}","Sibling":"v"},
             "When":{"Variant":"x","One":"x"}}
        ]}
        """;
        var fields = ScoCompiler.Compile(fieldScopes, true)!.Scope.Scopes.Single();
        Check(fields.Uses.Any(u => u.Name == "Variant" && u.Field == "FromFile" && u.Kind != "local") &&
            fields.Uses.Any(u => u.Name == "Sibling" && u.Field == "LocalTokens" && u.Kind != "local") &&
            fields.Uses.Any(u => u.Name == "Variant" && u.Field == "When" && u.Kind == "local") &&
            fields.Uses.Any(u => u.Name == "One" && u.Kind == "opaque-alias"),
            "field-specific visibility and one-hop aliases");
        const string packRoot = """
        {"Format":"2.9.0","ConfigSchema":{"Toggle":{"Default":"x"}},
        "AliasTokenNames":{"A":"Toggle"},"Changes":[{"Action":"Include","FromFile":"child.json"}]}
        """;
        var packChild = ScoCompiler.Compile("{\"Changes\":[{\"Action\":\"EditData\",\"Target\":\"{{A}}\"}]}", false)!;
        var packGraph = ScoIncludeGraph.Analyze(new Dictionary<string, ScoCompiler.Plan>
        {
            ["pack|content.json"] = ScoCompiler.Compile(packRoot, true)!,
            ["pack|child.json"] = packChild
        });
        Check(packGraph.PackBindings == 1 && packGraph.UnresolvedBindings == 0,
            "child receives root alias/config symbolic environment");

        // Native child reload must retain real parent without a nested stack.
        var identity = ScoIncludeIdentity.Create(typeof(IFakePatch), typeof(FakePatch))!;
        var parent = new FakePatch(null, "assets/parent.json", [5]);
        var child = new FakePatch(parent, "assets/child.json", [5, 7]);
        Check(identity.Capture(child)?.ParentPath == "assets/parent.json" &&
            identity.Capture(child)?.IndexPath == "5.7" && identity.Capture(parent)?.ParentPath == "content.json",
            "native patch identity including independent reload");
        Check(identity.Capture(new FakePatch(new FakePatch(null, "../bad.json", [1]), "x.json", [1, 2])) == null,
            "unqualified parent path remains unbound");

        // Admission pressure must not silently evict unrelated jobs on failure.
        var pressure = new ScoAnalysisQueue(3, 2000);
        Check(pressure.Offer("root", "r", new string('a', 400), true, 0) &&
            pressure.Offer("low", "r", new string('b', 100), false, 0), "pressure setup");
        Check(!pressure.Offer("cannot-fit", "r", new string('c', 600), false, 0), "refuse impossible offer");
        Check(pressure.TryTake(out var first) && first!.Key == "root" && pressure.Complete(first) &&
            pressure.TryTake(out var second) && second!.Key == "low", "failed offer preserves unrelated entries");
        var revisions = new ScoAnalysisQueue();
        Check(revisions.Offer("a", "r", "old", false, 0), "offer old");
        Check(revisions.TryTake(out var inFlight), "take old");
        Check(revisions.Offer("a", "r", "new", false, 0) && !revisions.Complete(inFlight!), "superseded result not published");
        Check(ScoAnalysisQueue.YieldMs(System.Diagnostics.Stopwatch.Frequency / 100, 0) >
            ScoAnalysisQueue.YieldMs(System.Diagnostics.Stopwatch.Frequency / 100, System.Diagnostics.Stopwatch.Frequency),
            "busy scheduling is throttled");
        long clock = 0;
        var budget = new ScoAdmissionBudget(1000, () => clock);
        Check(budget.CanSpend(), "initial admission burst"); budget.Charge(250);
        Check(!budget.CanSpend(), "budget debt"); clock = 4000;
        Check(budget.CanSpend(), "budget replenishes");
        Check(!ScoCompiledReplay.Worthwhile(81, 100) && ScoCompiledReplay.Worthwhile(79, 100),
            "measured CP baseline economics");

        // Minified parsed template should survive an actual restart without a
        // duplicate native parse or lexical whitespace saving.
        string minified = "{\"Changes\":[{\"Action\":\"EditData\",\"Entries\":{\"key\":\"" + new string('z', 3000) + "\"}}]}";
        var minifiedModel = Newtonsoft.Json.JsonConvert.DeserializeObject<Newtonsoft.Json.Linq.JObject>(minified, settings)!;
        string minifiedKey = ScoCompiledReplay.Key("minified", minified);
        string templateDir = Path.Combine(directory, "sco-minified");
        var minifiedReplay = new ScoCompiledReplay(templateDir);
        minifiedReplay.Qualify(minifiedKey, minified, minifiedModel.GetType(), settings, minifiedModel);
        minifiedReplay.Qualify(minifiedKey, minified, minifiedModel.GetType(), settings, minifiedModel);
        Check(Directory.EnumerateFiles(templateDir, "*.cpt").Count() == 1, "minified parsed template actually persisted");
        var restoredTemplate = new ScoCompiledReplay(templateDir);
        Check(restoredTemplate.TryReplay(minifiedKey, minifiedModel.GetType(), settings, out var restored) &&
            Newtonsoft.Json.Linq.JToken.DeepEquals(minifiedModel, (Newtonsoft.Json.Linq.JToken)restored!) &&
            !ReferenceEquals(restored, minifiedModel), "persistent parsed template replay");
        // HF05/HF06/HF07: no analysis during load or recent reads, duplicate
        // successful observations are suppressed, edited sources are not.
        long frequency = System.Diagnostics.Stopwatch.Frequency;
        Check(!ScoAnalysisQueue.CanAnalyze(false, 0, 10 * frequency) &&
            !ScoAnalysisQueue.CanAnalyze(true, 1, 10 * frequency) &&
            !ScoAnalysisQueue.CanAnalyze(true, 0, frequency) &&
            ScoAnalysisQueue.CanAnalyze(true, 0, 2 * frequency), "load-aware worker gate");
        Check(!ScoAnalysisQueue.LatestDue(5 * frequency, frequency, true) &&
            ScoAnalysisQueue.LatestDue(11 * frequency, frequency, true) &&
            !ScoAnalysisQueue.LatestDue(11 * frequency, frequency, false), "throttle latest reports");
        var completed = new ScoAnalysisQueue();
        Check(completed.Offer("p|file", "r", "old", false, 0) && completed.TryTake(out var done) &&
            completed.Complete(done!, true), "completion recorded");
        Check(completed.Offer("p|file", "r", "old", false, 0) && !completed.TryTake(out _),
            "completed source observation skips redundant work");
        Check(completed.Offer("p|file", "r", "edited", false, 0) && completed.TryTake(out var changed) &&
            changed!.Source == "edited", "changed source invalidates completed observation");

        // CP-qualified disk baseline must persist the admitted template as well.
        string sharedDir = Path.Combine(directory, "sco-shared-template");
        var shared = new ScoCompiledReplay(sharedDir);
        string sharedKey = ScoCompiledReplay.SharedKey("fixture-minified");
        shared.Qualify(sharedKey, minified, minifiedModel.GetType(), settings, minifiedModel, 10 * frequency);
        shared.Qualify(sharedKey, minified, minifiedModel.GetType(), settings, minifiedModel, 10 * frequency);
        Check(Directory.EnumerateFiles(sharedDir, "*.cpt").Count() == 1, "CP baseline template persisted");
        var sharedRestart = new ScoCompiledReplay(sharedDir);
        Check(sharedRestart.TryReplay(sharedKey, minifiedModel.GetType(), settings, out var sharedModel) &&
            Newtonsoft.Json.Linq.JToken.DeepEquals(minifiedModel, (Newtonsoft.Json.Linq.JToken)sharedModel!),
            "CP baseline template reopens with original shared key");

        var dependency = new ScoDependencyCache();
        object contextA = new(), contextB = new();
        IReadOnlySet<string> rawNames = new HashSet<string> { "Alias", "Season" };
        IReadOnlySet<string> resolvedNames = new HashSet<string> { "Choice", "Season" };
        Check(!dependency.TryGet(contextA, rawNames, out _, out var request) && request != null, "cold scope");
        dependency.Put(request!, resolvedNames);
        Check(dependency.TryGet(contextA, rawNames, out var resolved, out _) && ReferenceEquals(resolved, resolvedNames), "same scope dependency union");
        Check(!dependency.TryGet(contextB, rawNames, out _, out _), "no cross-context dependency union");
        Check(!dependency.TryGet(contextA, new HashSet<string> { "Season", "Alias" }, out _, out _), "ordered dependency key");
        var mutation = dependency.BeginMutation(contextA);
        var nested = dependency.BeginMutation(contextA);
        Check(!dependency.TryGet(contextA, rawNames, out _, out var during) && during == null, "no cache during nested mutation");
        dependency.EndMutation(nested); dependency.EndMutation(mutation);
        dependency.Put(request!, resolvedNames);
        Check(!dependency.TryGet(contextA, rawNames, out _, out _), "stale request cannot republish after mutation");
        var cheap = new ScoWorkEconomics(4, minimumNativeTicks: 100);
        for (int i = 0; i < 4; i++) cheap.ObserveNative(10);
        Check(!cheap.ShouldAttempt && !cheap.ShouldSample, "cheap native bypasses all guards");
        var expensive = new ScoWorkEconomics(4, minimumNativeTicks: 100);
        for (int i = 0; i < 4; i++) expensive.ObserveNative(1000);
        Check(expensive.ShouldAttempt && expensive.AcceptGuard(100), "profitable guard admitted");
        Check(!expensive.AcceptGuard(1000) && !expensive.ShouldAttempt, "guard cost trips circuit breaker");
        var adaptive = new ScoDependencyCache(adaptive: true);
        Check(!adaptive.TryGet(contextA, rawNames, out _, out var firstAdmission) && firstAdmission == null, "first dependency observation bypasses");
        Check(!adaptive.TryGet(contextA, rawNames, out _, out var repeatedAdmission) && repeatedAdmission != null, "repeat dependency admission");
        adaptive.Put(repeatedAdmission!, resolvedNames);
        Check(adaptive.TryGet(contextA, rawNames, out var adaptiveResult, out _) && ReferenceEquals(adaptiveResult, resolvedNames), "adaptive native union hit");
        for (int i = 0; i < 160; i++)
        {
            var key = new HashSet<string> { "Dynamic" + i };
            adaptive.TryGet(contextA, key, out _, out _);
            adaptive.TryGet(contextA, key, out _, out var add);
            adaptive.Put(add!, resolvedNames);
        }
        Check(adaptive.TryGet(contextA, rawNames, out _, out _), "adaptive capacity preserves hot initial entry");
        var items = new[] {
            new KeyValuePair<string, string?>("other1", "3"), new("HasMod1", "1"),
            new("other2", "3"), new("HasMod2", "2"), new("HasMod3", "1")
        };
        int[] calls = new int[items.Length]; int selectorCalls = 0;
        int Rank(KeyValuePair<string, string?> item) { calls[selectorCalls++] = Array.IndexOf(items, item); return int.Parse(item.Value!); }
        var expectedOrder = items.OrderBy(x => int.Parse(x.Value!)).ToArray();
        var deferredOrder = ScoConstructionPlans.Order(items, Rank, true);
        Check(selectorCalls == 0 && deferredOrder.SequenceEqual(expectedOrder) &&
            selectorCalls == items.Length && calls.SequenceEqual(Enumerable.Range(0, items.Length)), "stable plan, exactly one deferred native rank per item");
        selectorCalls = 0;
        Check(deferredOrder.SequenceEqual(expectedOrder), "stable plan replay");
        var invalidRank = items.Select((x, i) => new KeyValuePair<string, string?>(x.Key, (i % 2 == 0 ? -1 : 8).ToString())).ToArray();
        Check(ScoConstructionPlans.Order(invalidRank, x => int.Parse(x.Value!), true).SequenceEqual(invalidRank.OrderBy(x => int.Parse(x.Value!))), "unexpected rank stable fallback");
        Check(ScoConstructionPlans.Order(items, x => int.Parse(x.Value!), false).SequenceEqual(expectedOrder), "unqualified order native");
        object patchA = new(), patchB = new(), patchC = new(), pendingPatch = new();
        var affected = new Dictionary<string, HashSet<object>>(StringComparer.OrdinalIgnoreCase) { ["A"] = [patchA, patchB], ["B"] = [patchB, patchC] };
        var pendingSelection = new HashSet<object> { pendingPatch };
        var rates = new Dictionary<object, int> { [patchA] = 1, [patchB] = 3, [patchC] = 2 };
        int rateReads = 0;
        int Rate(object item) { rateReads++; return rates[item]; }
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "a", "B", "missing" }, 1, Rate, _ => true)!.SequenceEqual(new[] { patchA, patchB, pendingPatch }) && rateReads == 3, "changed token union, rate filtering and pending precedence");
        rateReads = 0;
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "A", "B" }, -1, Rate, _ => true)!.SequenceEqual(new[] { patchA, patchB, patchC, pendingPatch }) && rateReads == 0, "All update avoids rate reads");
        affected["A"].Remove(patchA); rates[patchB] = 2; pendingSelection.Clear(); pendingSelection.Add(patchC);
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "A" }, 1, Rate, _ => true)!.SequenceEqual(new[] { patchC }), "live mutation and pending changes, no stale selection");
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "A" }, 1, Rate, _ => false) == null, "foreign patch type native fallback");
        rateReads = 0;
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "A", "A", "A" }, 1, Rate, _ => true)!.SequenceEqual(new[] { patchC }) && rateReads == 1, "rejected native rate memoized per synchronous selection");
        rates[patchB] = 1;
        Check(ScoContextOps.Select(affected, pendingSelection, new[] { "A" }, 1, Rate, _ => true)!.SequenceEqual(new[] { patchB, patchC }), "rejected rate never persists between selections");
        // Native Include path templates preserve case-insensitive first
        // occurrence, native token syntax and distinct array identity.
        var paths = new ScoPathCache();
        object lexer = new();
        int nativeSplits = 0;
        IEnumerable<string> NativeSplit(object _, string? raw, string delimiter, bool ignore, bool trim)
        {
            nativeSplits++;
            if (raw == "{{Random:a,b}},C") return ["{{Random: a, b}}", "C", "c"];
            if (raw == "{{bad,a") throw new InvalidOperationException("native malformed");
            return (raw ?? "").Split(delimiter).Select(x => trim ? x.Trim() : x).Where(x => !ignore || x.Length != 0);
        }
        foreach (string? raw in new string?[] { null, "", "  ", "A", "a, A, b, , B,c", "  {{malformed", "ü,Ü,é" })
        {
            var expected = NativeSplit(lexer, raw, ",", true, true).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
            int before = nativeSplits;
            Check(paths.Get(lexer, raw, ",", true, true, NativeSplit, true).SequenceEqual(expected) && nativeSplits == before,
                "literal path parity without native lexer");
        }
        string[] initialPaths = paths.Get(lexer, "{{Random:a,b}},C", ",", true, true, NativeSplit, true);
        int beforeReplay = nativeSplits;
        initialPaths[0] = "changed";
        Check(paths.Get(lexer, "{{Random:a,b}},C", ",", true, true, NativeSplit, true).SequenceEqual(new[] { "{{Random: a, b}}", "C" }) &&
            nativeSplits == beforeReplay, "complex template cached; arrays isolated");
        Check(paths.Get(lexer, "x|y", "|", true, true, NativeSplit, true).SequenceEqual(new[] { "x", "y" }),
            "unsupported split flags native");
        for (int i = 0; i < 2; i++)
        {
            try { paths.Get(lexer, "{{bad,a", ",", true, true, NativeSplit, true); throw new Exception("expected native parse error"); }
            catch (InvalidOperationException ex) { Check(ex.Message == "native malformed", "native error remains authoritative"); }
        }
        var childOne = new TokenFixture("one");
        var parentToken = new TokenFixture("parent", childOne, new TokenFixture("two"));
        LexFixture[] roots = [new TokenFixture("first"), new LexFixture("literal"), parentToken];
        var recursiveTokens = (IEnumerable<TokenFixture>)ScoNativeOps.Placeholders<LexFixture, TokenFixture>(roots, true, o => ((TokenFixture)o).Children);
        Check(recursiveTokens.Select(x => x.Name).SequenceEqual(new[] { "parent", "two", "one", "first" }), "CP reverse DFS order");
        var flat = (IEnumerable<TokenFixture>)ScoNativeOps.Placeholders<LexFixture, TokenFixture>(roots, false, o => ((TokenFixture)o).Children);
        Check(flat.Select(x => x.Name).SequenceEqual(new[] { "first", "parent" }), "nonrecursive order");
        using (var cursor = recursiveTokens.GetEnumerator())
        {
            Check(cursor.MoveNext() && cursor.Current == parentToken, "yield parent first");
            parentToken.Children = [new TokenFixture("new child")];
            Check(cursor.MoveNext() && cursor.Current.Name == "new child", "read children at native resume boundary");
        }
        Check(!((IEnumerable<TokenFixture>)ScoNativeOps.Placeholders<LexFixture, TokenFixture>(new LexFixture[] { new("literal") }, true, _ => null)).Any(), "constant literal no placeholders");
        Check(ScoNativeOps.RawTokenName("Season", false) == "{{Season}}" && ScoNativeOps.RawTokenName("Season", true) == "Season", "raw no-arg rendering");
        var literalSets = new ScoConstantSetCache();
        IReadOnlySet<string> literalSet = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "first", "SECOND" };
        Check(!literalSets.TryGet("first, SECOND", out _), "cold constant native");
        literalSets.Put("first, SECOND", literalSet);
        Check(literalSets.TryGet("first, SECOND", out var constant) && ReferenceEquals(constant, literalSet)
            && !literalSets.TryGet("SECOND, first", out _) && !literalSets.TryGet("first, second", out _), "exact literal identity and order");
        var installed = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "Pathoschild.ContentPatcher", "Test.Mod" };
        foreach (string[] query in new[] { new[] { "missing" }, new[] { "TEST.MOD" }, new[] { "not", "test.mod", "test.mod" }, Array.Empty<string>() })
            Check(ScoNativeOps.ContainsInstalled(installed, "nonempty", query) == installed.Overlaps(query), "native HasMod OR membership");
        Check(!ScoNativeOps.ContainsInstalled(installed, "  ", ["Test.Mod"]), "native empty contains rule");
        ScoFlatTests.Run(directory);
        Console.WriteLine("SCO source analysis, graph and qualified cache fixtures passed.");
    }
}

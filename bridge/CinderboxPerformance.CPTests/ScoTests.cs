using CinderboxPerformance;
internal static class ScoTests
{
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
        Console.WriteLine("SCO source analysis, graph and qualified cache fixtures passed.");
    }
}

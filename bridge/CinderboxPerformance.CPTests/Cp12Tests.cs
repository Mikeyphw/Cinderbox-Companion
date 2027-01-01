using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Text.Json.Nodes;
using System.Diagnostics;

internal static class Cp12Tests
{
    public sealed class Model
    {
        public string? Enabled { get; set; }
        public List<string> Values { get; set; } = [];
        public Dictionary<string, string> When { get; set; } = new();
        public JObject? Entries { get; set; }
        public long Number { get; set; }
        public double Float { get; set; }
        public byte[]? Bytes { get; set; }
        public int? Nil { get; set; }
    }
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run()
    {
        const string json = """{"Enabled":true,"Values":[false,true,"text"],"When":{"flag":false},"Entries":{"raw":true,"array":[1,2.5,null,{"dot.name":"é","empty":{},"a b":[]}]},"Number":1234567890,"Float":2.25,"Bytes":"AQID","Nil":null}""";
        Check(CpTokenCache.TryParse(json, out var tree), "source parse");
        var tape = CpReplayTape.Create(tree!, 64 * 1024)!;
        Check(tape != null, "admitted token tape");
        using var legacy = new CpJsonAdmission.ReplayReader(tree!);
        var baseline = Newtonsoft.Json.JsonSerializer.CreateDefault().Deserialize<Model>(legacy);
        using var reader1 = tape!.OpenReader();
        var replay = Newtonsoft.Json.JsonSerializer.CreateDefault().Deserialize<Model>(reader1);
        Check(JsonConvert.SerializeObject(baseline) == JsonConvert.SerializeObject(replay), "exact typed replay parity");
        Check(replay!.Enabled == "true" && replay.Values[0] == "false" && replay.Entries!["raw"]!.Type == JTokenType.Boolean, "typed string and raw bool");
        Check(replay.Bytes!.SequenceEqual(new byte[] { 1, 2, 3 }), "byte conversion");
        Check(CpJsonAdmission.ExactModelParity(baseline!, replay, typeof(Model), new JsonSerializerSettings()), "stream compares exact model");
        var indented = new JsonSerializerSettings { Formatting = Formatting.Indented, StringEscapeHandling = StringEscapeHandling.EscapeNonAscii };
        Check(CpJsonAdmission.ExactModelParity(baseline!, replay, typeof(Model), indented), "formatting and escaping preserved");
        replay.Entries!["raw"] = false;
        Check(!CpJsonAdmission.ExactModelParity(baseline!, replay, typeof(Model), indented), "stream catches differing scalar");
        replay.Values.Clear();
        ((JObject)tree!)["Enabled"] = false;
        using var reader2 = tape.OpenReader();
        var second = Newtonsoft.Json.JsonSerializer.CreateDefault().Deserialize<Model>(reader2);
        Check(JsonConvert.SerializeObject(second) == JsonConvert.SerializeObject(baseline), "source and model mutations isolated");
        using var x = new CpJsonAdmission.ReplayReader(JObject.Parse(json));
        using var y = tape.OpenReader();
        while (x.Read())
        {
            Check(y.Read() && x.TokenType == y.TokenType && Equals(x.Value, y.Value) && x.Depth == y.Depth && x.Path == y.Path,
                "token order, scalar type, depth and path parity");
        }
        Check(!y.Read(), "exact stream termination");
        Check(CpReplayTape.Create(new JObject { ["date"] = DateTime.UtcNow }, 4096) == null, "unsupported scalar refused");
        Check(CpReplayTape.Create(new JObject { ["x"] = new string('a', 5000) }, 4096) == null, "bounded tape bytes");
        var cache = new CpAdaptiveReplayCache(2, 4, 2048, 64 * 1024, 8);
        long expensive = Stopwatch.Frequency / 1000;
        bool Admit(string key) => cache.ShouldQualify(key, expensive, 0);
        Check(!Admit("disabled"), "disabled no admission");
        cache.SetEnabled(true);
        Check(!Admit("hot") && Admit("hot") && cache.Promote("hot", tape), "repeat-only admission");
        for (int i = 0; i < 100; i++) Check(!Admit("scan" + i), "one-shot scan refused");
        Check(cache.TryGet("hot", out var hot) && ReferenceEquals(hot, tape), "hot survives scan");
        foreach (string key in new[] { "a", "b", "c", "d" })
        {
            Check(!Admit(key) && Admit(key) && cache.Promote(key, tape), "repeat promotion");
        }
        var state = cache.Snapshot();
        Check(state.Count == 4 && state.Evictions == 1 && state.EstimatedBytes <= 64 * 1024, "growth then bounded eviction");
        cache.Reject("d");
        Check(!cache.TryGet("d", out _) && !Admit("d"), "bad tape removes and suppresses");
        var report = JsonNode.Parse(System.Text.Json.JsonSerializer.Serialize(cache.Report()))!;
        Check(report["historyEntries"]!.GetValue<int>() <= 8 && report["growths"]!.GetValue<long>() > 0, "bounded history and growth");
        cache.SetEnabled(false);
        Check(cache.Snapshot().Count == 0 && !cache.TryGet("a", out _), "release on disable");
        cache.SetEnabled(true);
        Check(!Admit("d"), "history cleared on restart");
        var economical = new CpAdaptiveReplayCache();
        economical.SetEnabled(true);
        long ordinary = Stopwatch.Frequency / 2000;
        Check(!economical.ShouldQualify("ordinary", ordinary, 0) && !economical.ShouldQualify("ordinary", ordinary, 0) && economical.ShouldQualify("ordinary", ordinary, 0), "ordinary third observation");
        Check(!economical.ShouldQualify("ordinary", ordinary, 0), "one qualification reservation per key");
        for (int i = 0; i < 4; i++) Check(!economical.ShouldQualify("cheap", 0, 0), "cheap deferral");
        Check(economical.ShouldQualify("cheap", 0, 0), "cheap fifth observation");
        Check(!economical.ShouldQualify("budget", expensive, 0) && !economical.ShouldQualify("budget", expensive, Stopwatch.Frequency), "budget exhaustion");
        var cfg = new PerformanceConfig { ContentPatcherMode = "Replay", ContentPatcherAdaptiveReplay = true };
        Check(cfg.Scenario() == "cp12", "isolated CP12 config");
        cfg.ContentPatcherIncludeOptimization = true;
        Check(cfg.Scenario() == "custom", "combined CP11/12 not mislabelled");
        Console.WriteLine("CP12 immutable tape typed replay, isolation, frequency admission and bounds passed.");
    }
}

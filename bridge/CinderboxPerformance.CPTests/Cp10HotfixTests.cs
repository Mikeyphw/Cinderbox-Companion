using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Text.Json.Nodes;

internal static class Cp10HotfixTests
{
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal sealed class Model
    {
        public string? Enabled { get; set; }
        public List<string> Values { get; set; } = [];
        public Dictionary<string, string> When { get; set; } = new();
        public JObject? Entries { get; set; }
    }

    internal static void Run(string root)
    {
        string dir = Path.Combine(root, "cp10-hf");
        var cache = new CpTokenCache(dir, diskBudget: 1024 * 1024, entryBudget: 1600);
        var token = new JObject { ["x"] = "value" };
        string Key(int i) => CpTokenCache.Key("test", i.ToString());
        for (int i = 0; i < 1500; i++)
            Check(cache.TryWrite(Key(i), token), "large library publish");
        Check(cache.Snapshot().Scans == 1 && cache.Snapshot().Entries == 1500, "single directory scan");
        Check(cache.TryRead(Key(0), out _), "early entry survives large library");
        for (int i = 1500; i < 1601; i++)
            Check(cache.RememberRejection(Key(i), "model-parity"), "negative publish");
        Check(cache.Snapshot().Entries == 1600 && cache.Snapshot().Evictions == 1, "shared count bound");
        Check(cache.TryRead(Key(0), out _) && !cache.TryRead(Key(1), out _), "LRU eviction");
        var reopen = new CpTokenCache(dir, entryBudget: 1600);
        Check(reopen.TryReadRejection(Key(1600), out var reason) && reason == "model-parity", "persistent negative hit");
        Check(!reopen.TryReadRejection(CpTokenCache.Key("new-policy", "1600"), out _), "policy change invalidates rejection");
        Check(!reopen.TryReadRejection(Key(1601), out _), "source change invalidates rejection");
        Check(!reopen.RememberRejection(Key(1601), "cache-io"), "transient rejection not persisted");
        Check(reopen.Snapshot().Scans == 1, "reopen only scans once");
        var bytes = new CpTokenCache(Path.Combine(root, "cp10-bytes"), diskBudget: 150, entryBudget: 10);
        Check(bytes.TryWrite(Key(0), token) && bytes.TryWrite(Key(1), token), "byte-pressure writes");
        Check(bytes.Snapshot().Entries == 1 && bytes.Snapshot().Bytes <= 150, "byte pressure evicts");
        Check(!bytes.TryWrite(Key(2), new JObject { ["x"] = new string('a', 200) }) && bytes.TryRead(Key(1), out _), "oversize does not evict");
        const string json = """{"Enabled":true,"Values":[false,true],"When":{"flag":false},"Entries":{"raw":true}}""";
        var original = JsonConvert.DeserializeObject<Model>(json);
        Check(CpTokenCache.TryParse(json, out var tree), "CP-shaped parse");
        using var reader = new CpJsonAdmission.ReplayReader(tree!);
        var replay = Newtonsoft.Json.JsonSerializer.CreateDefault().Deserialize<Model>(reader);
        Check(JsonConvert.SerializeObject(original) == JsonConvert.SerializeObject(replay), "typed boolean lexical parity");
        Check(replay!.Enabled == "true" && replay.Values[0] == "false" && replay.Entries!["raw"]!.Type == JTokenType.Boolean, "raw boolean stays boolean");
        Check(CpJsonAdmission.Difference("""{"x":"true"}""", """{"x":"True"}""") == "value-String", "redacted parity diagnostic");
        Check(CpJsonAdmission.Difference("""{"x":true}""", """{"x":"true"}""") == "type-Boolean-String", "type distinction");
        Check(CpJsonAdmission.Difference("""{"a":1,"b":2}""", """{"b":2,"a":1}""") == "property-order-or-name", "property order retained");
        var metrics = new CpProfileMetrics(partitioned: true);
        for (int i = 0; i < 1000; i++)
            metrics.Record(new("include", "pack", i.ToString(), ""), i + 1, false);
        metrics.Record(new("include", "slow-pack", "1001", ""), 100000, false, 10, 1);
        metrics.Record(new("include", "child-pack", "1002", ""), 90000, false, 90000, 2);
        var snapshot = metrics.Capture();
        metrics.Record(new("include", "later", "1003", ""), 1000000, false);
        var report = JsonNode.Parse(System.Text.Json.JsonSerializer.Serialize(snapshot()))!;
        Check(report["slowIncludes"]![0]!["pack"]!.GetValue<string>() == "slow-pack", "late overflow inclusive attribution");
        Check(report["slowIncludes"]![0]!["overflow"]!.GetValue<bool>(), "overflow marked");
        Check(report["slowSelfIncludes"]![0]!["pack"]!.GetValue<string>() == "child-pack", "nested exclusive attribution");
        Check(report["slowIncludes"]!.AsArray().Count == 64 && report["slowSelfIncludes"]!.AsArray().Count == 64, "bounded top lists");
        Check(report["overflowCalls"]!.GetValue<long>() == 810, "snapshot is immutable and exact");
        Console.WriteLine("CP10 HF01–HF03 indexed capacity, rejection, typed replay and slow Include attribution passed.");
    }
}

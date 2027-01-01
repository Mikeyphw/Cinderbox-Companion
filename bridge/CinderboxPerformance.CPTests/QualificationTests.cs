using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Text.Json;

internal static class QualificationTests
{
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run(string root)
    {
        var hist = new QualificationHistogram();
        hist.Record(double.NaN); hist.Record(-1);
        for (int i = 0; i < 970; i++) hist.Record(16.4);
        for (int i = 0; i < 20; i++) hist.Record(40.2);
        for (int i = 0; i < 9; i++) hist.Record(80);
        hist.Record(1201);
        var h = JObject.FromObject(hist.Report());
        Check((long)h["samples"]! == 1000 && (long)h["over33"]! == 30 &&
              (long)h["over50"]! == 10 && (long)h["over1000"]! == 1, "bounded histogram counts");
        Check((int)h["p50MsUpper"]! == 17 && (int)h["p99MsUpper"]! == 41, "nearest rank percentile bound");
        var overflow = new QualificationHistogram(); overflow.Record(1500);
        Check(JObject.FromObject(overflow.Report())["p99MsUpper"]!.Type == JTokenType.Null, "not a false capped percentile");
        var trace = new QualificationTrace();
        trace.Ready("Maps/A"); trace.Ready("maps/a"); trace.Invalidated(3);
        var t = JObject.FromObject(trace.Report());
        Check((int)t["distinct"]! == 1 && (long)t["ready"]! == 2 && (long)t["invalidatedAssets"]! == 3, "asset trace");
        for (int i = 0; i < 5000; i++) trace.Ready("asset" + i);
        t = JObject.FromObject(trace.Report());
        Check((int)t["distinct"]! == 4096 && (bool)t["truncated"]!, "trace cap");
        var cfg = new PerformanceConfig { ContentPatcherMode = "Off" };
        Check(cfg.Scenario() == "baseline", "baseline has all optimizations off");
        cfg.ContentPatcherExpressions = cfg.ContentPatcherPatchEvaluation = true;
        Check(cfg.Scenario() == "cp03-04", "isolated evaluation");
        cfg.ContentPatcherAssetCache = cfg.ContentPatcherTexturePatches = cfg.ContentPatcherMapPatches = true;
        cfg.ContentPatcherMode = "Replay";
        Check(cfg.Scenario() == "combined", "combined eligibility");
        Check(!cfg.SameQualificationSettings(new PerformanceConfig()), "config change invalidates run");
        var reportPath = Path.Combine(root, "qualification", "cp07-test.json");
        QualificationFiles.Write(reportPath, new { checkpoint = "startup" });
        QualificationFiles.Write(reportPath, new { checkpoint = "complete" });
        Check(JObject.Parse(File.ReadAllText(reportPath))["checkpoint"]!.Value<string>() == "complete" && !File.Exists(reportPath + ".tmp"), "atomic checkpoint replace");

        string asyncPath = Path.Combine(root, "qualification", "cp09-test.json");
        int errors = 0;
        var writer = new QualificationWriter(asyncPath, _ => Interlocked.Increment(ref errors));
        for (int i = 0; i < 100; i++) writer.Enqueue(new { checkpoint = i });
        Check(SpinWait.SpinUntil(() =>
        {
            try { return JObject.Parse(File.ReadAllText(asyncPath))["checkpoint"]!.Value<int>() == 99; }
            catch (IOException) { return false; }
        }, TimeSpan.FromSeconds(10)), "final cumulative checkpoint survives coalescing");
        Check(errors == 0 && !File.Exists(asyncPath + ".tmp") && File.Exists(reportPath), "independent reports and atomic writes");

        // Original synthetic workload, scaled to the measured combined physical patch count.
        // It is not a copy of either pack and cannot prove real asset equivalence.
        var changes = new JArray();
        for (int i = 0; i < 3554; i++)
            changes.Add(new JObject { ["Action"] = "EditData", ["Target"] = "Data/Synthetic" + i,
                ["When"] = new JObject { ["Season"] = i % 2 == 0 ? "spring" : "winter" },
                ["Entries"] = new JObject { ["k" + i] = "value/{{ExampleToken}}/" + i } });
        var doc = new JObject { ["Format"] = "2.9.1", ["Changes"] = changes };
        string json = doc.ToString(Newtonsoft.Json.Formatting.None);
        var cache = new CpTokenCache(Path.Combine(root, "large-cp07"));
        Check(CpTokenCache.TryParse(json, out var parsed) && JToken.DeepEquals(doc, parsed), "large JSON replay parse parity");
        string key = CpTokenCache.Key("cp07-test", json);
        Check(cache.TryWrite(key, parsed!), "large persistent write");
        Check(cache.TryRead(key, out var read) && JToken.DeepEquals(doc, read), "large persistent replay parity");
        ((JArray)((JObject)read!)["Changes"]!).RemoveAt(0);
        Check(cache.TryRead(key, out var reread) && JToken.DeepEquals(doc, reread), "isolated warm graph");
        Check(!cache.TryRead(CpTokenCache.Key("cp07-test", json + " "), out _), "large source invalidation");
        Console.WriteLine("CP07 histogram, capture contracts and 3554-patch synthetic workload passed.");
    }
}

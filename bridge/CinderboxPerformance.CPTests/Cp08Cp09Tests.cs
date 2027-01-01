using System.Reflection;
using System.Text.Json;
using CinderboxPerformance;

// Only the ownership contract is linked into standalone tests, not the SMAPI runtime.
namespace CinderboxPerformance
{
    internal static class CpDetailedProfiler
    {
        internal const string Owner = "Mikeyphw.CinderboxPerformance.CP09.Observer";
        internal static void Prefix() { }
        internal static void Unexpected() { }
    }
}

internal static class Cp08Cp09Tests
{
    private static void Check(bool result, string why) { if (!result) throw new Exception(why); }
    private static void Prefix() { }
    internal static void Run()
    {
        const BindingFlags flags = BindingFlags.Static | BindingFlags.NonPublic;
        var observer = typeof(CpDetailedProfiler).GetMethod("Prefix", flags)!;
        var unexpected = typeof(CpDetailedProfiler).GetMethod("Unexpected", flags)!;
        var foreign = typeof(Cp08Cp09Tests).GetMethod("Prefix", flags)!;
        Check(CpHookOwnership.IsObserver(CpDetailedProfiler.Owner, observer), "own observer is transparent");
        Check(!CpHookOwnership.IsObserver("foreign", observer), "wrong owner refused");
        Check(!CpHookOwnership.IsObserver(CpDetailedProfiler.Owner, foreign), "spoofed declaring type refused");
        Check(!CpHookOwnership.IsObserver(CpDetailedProfiler.Owner, unexpected), "unknown observer method refused");
        var metrics = new CpProfileMetrics(2);
        var key = new CpProfileKey("map", "pack", "1.2", "Maps/Test");
        Parallel.For(0, 1000, _ => metrics.Record(key, 10, false));
        metrics.Record(new("data", "other", "1", "Data/Test"), 20, true);
        metrics.Record(new("other", "overflow", "", ""), 30, true);
        metrics.Record(new("other", "overflow2", "", ""), 40, false);
        using var doc = JsonDocument.Parse(JsonSerializer.Serialize(metrics.Report()));
        var root = doc.RootElement;
        Check(root.GetProperty("distinct").GetInt32() == 2 && root.GetProperty("overflowCalls").GetInt64() == 2 &&
              root.GetProperty("overflowErrors").GetInt64() == 1, "bounded aggregation and overflow");
        Check(root.GetProperty("rows")[0].GetProperty("calls").GetInt64() == 1000, "concurrent counts exact");
        Check(root.GetProperty("rows")[1].GetProperty("errors").GetInt64() == 1, "exceptions recorded");
        var fast = new CpProfileMetrics(2, true);
        Parallel.For(0, 1000, i => fast.Record(new("token-text", "", "", ""), 10, i % 10 == 0));
        fast.Record(new("condition", "", "", ""), 20, false);
        fast.Record(new("context-update", "", "", ""), 30, false);
        using var hot = JsonDocument.Parse(JsonSerializer.Serialize(fast.Report()));
        Check(hot.RootElement.GetProperty("rows")[0].GetProperty("calls").GetInt64() == 1000 &&
            hot.RootElement.GetProperty("rows")[0].GetProperty("errors").GetInt64() == 100 &&
            hot.RootElement.GetProperty("overflowCalls").GetInt64() == 1, "fast lanes preserve counters and global budget");
        var partitioned = new CpProfileMetrics(partitioned: true);
        for (int i = 0; i < 10000; i++)
            partitioned.Record(new("patch-context", "pack", i.ToString(), "asset"), 10, false);
        partitioned.Record(new("SaveLoaded", "mod", "handler", ""), 100, true);
        partitioned.Record(new("world-initialization", "", "", ""), 200, false);
        using var split = JsonDocument.Parse(JsonSerializer.Serialize(partitioned.Report()));
        var phases = split.RootElement.GetProperty("phases").EnumerateArray().ToDictionary(p => p.GetProperty("phase").GetString()!);
        Check(phases["patch-context"].GetProperty("distinct").GetInt32() == 512 &&
            phases["patch-context"].GetProperty("calls").GetInt64() == 10000 &&
            phases["patch-context"].GetProperty("overflowCalls").GetInt64() == 9488, "patch budget preserves aggregate");
        Check(phases["SaveLoaded"].GetProperty("distinct").GetInt32() == 1 &&
            phases["world-initialization"].GetProperty("distinct").GetInt32() == 1, "lifecycle and world budgets independent");
        var expected = new Newtonsoft.Json.JsonSerializerSettings();
        expected.Converters.Add(new Newtonsoft.Json.Converters.StringEnumConverter());
        var actual = new Newtonsoft.Json.JsonSerializerSettings();
        actual.Converters.Add(new Newtonsoft.Json.Converters.StringEnumConverter());
        var refusal = CpJsonAdmission.Refusal(actual, expected);
        Check(refusal == null, "equivalent settings admitted: " + refusal);
        actual.Context = new System.Runtime.Serialization.StreamingContext(System.Runtime.Serialization.StreamingContextStates.Other, new object());
        Check(CpJsonAdmission.Refusal(actual, expected) == "settings-property:Context", "custom context refused");
        actual.Context = expected.Context;
        actual.Converters.Add(new Newtonsoft.Json.Converters.VersionConverter());
        Check(CpJsonAdmission.Refusal(actual, expected) == "converter-count", "unknown extra converter refused");
        actual.Converters.RemoveAt(1);
        ((Newtonsoft.Json.Converters.StringEnumConverter)actual.Converters[0]).AllowIntegerValues = false;
        Check(CpJsonAdmission.Refusal(actual, expected)?.StartsWith("converter-property:") == true, "converter behavior change refused");
        ((Newtonsoft.Json.Converters.StringEnumConverter)actual.Converters[0]).AllowIntegerValues = true;
        actual.MaxDepth = 17;
        Check(CpJsonAdmission.Refusal(actual, expected) == "settings-property:MaxDepth", "changed settings refused");
        Check(!new PerformanceConfig().DetailedProfilingEnabled, "profiling opt-in");
        Console.WriteLine("CP08–CP09 ownership and bounded timing contracts passed.");
    }
}

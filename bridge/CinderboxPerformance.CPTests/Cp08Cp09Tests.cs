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
        Check(!new PerformanceConfig().DetailedProfilingEnabled, "profiling opt-in");
        Console.WriteLine("CP08–CP09 ownership and bounded timing contracts passed.");
    }
}

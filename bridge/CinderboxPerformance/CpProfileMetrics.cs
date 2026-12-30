using System.Diagnostics;

namespace CinderboxPerformance;

internal readonly record struct CpProfileKey(string Phase, string Pack, string Patch, string Asset);
internal sealed class CpProfileMetrics(int limit = 2048, bool partitioned = false)
{
    // Fixed phase budgets sum to 2048. Unknown phases share a small reserved bucket.
    private static readonly Dictionary<string, int> Budgets = new(StringComparer.Ordinal)
    {
        ["patch-context"] = 512, ["include"] = 192, ["data-edits"] = 192,
        ["map-merge"] = 128, ["map-warps"] = 96, ["image-source"] = 96,
        ["asset-dispatch"] = 128, ["context-update"] = 16, ["condition"] = 16,
        ["token-text"] = 16, ["SaveLoaded"] = 256, ["DayStarted"] = 256,
        ["world-initialization"] = 32, ["location-reload"] = 32, ["morning-setup"] = 32,
        ["other"] = 48
    };
    private sealed class Counter
    {
        internal long Calls, Ticks, Maximum, Errors;
        internal void Add(long ticks, bool error)
        { Calls++; Ticks += ticks; Maximum = Math.Max(Maximum, ticks); if (error) Errors++; }
    }
    private sealed class Phase
    {
        internal int Distinct;
        internal readonly Counter Total = new(), Overflow = new();
    }
    private readonly Dictionary<CpProfileKey, Counter> rows = new();
    private readonly Dictionary<string, Phase> phases = new(StringComparer.Ordinal);
    private readonly Counter overflow = new();
    private readonly object gate = new();
    // These high-frequency unattributed lanes admit through the normal budget
    // once, then use the same counters without dictionary hashing on each call.
    private (Phase Phase, Counter Row)? tokenLane, conditionLane, contextLane;
    private const int SlowIncludeLimit = 64;
    private sealed record IncludeSample(CpProfileKey Key, long Ticks, long SelfTicks, int Depth, bool Overflow, bool Error);
    private readonly PriorityQueue<IncludeSample, long> slowIncludes = new();
    private readonly PriorityQueue<IncludeSample, long> slowSelfIncludes = new();

    private static void Retain(PriorityQueue<IncludeSample, long> queue, IncludeSample sample, long rank)
    {
        if (queue.Count == SlowIncludeLimit)
        {
            if (queue.TryPeek(out _, out long minimum) && rank <= minimum) return;
            queue.Dequeue();
        }
        queue.Enqueue(sample, rank);
    }
    private void Include(CpProfileKey key, long ticks, long selfTicks, int depth, bool overflowed, bool error)
    {
        if (key.Phase != "include") return;
        var sample = new IncludeSample(key, ticks, Math.Clamp(selfTicks, 0, ticks), depth, overflowed, error);
        Retain(slowIncludes, sample, ticks);
        Retain(slowSelfIncludes, sample, sample.SelfTicks);
    }

    internal void Record(CpProfileKey key, long elapsed, bool error, long? selfTicks = null, int depth = 0)
    {
        lock (gate)
        {
            elapsed = Math.Max(0, elapsed);
            bool plain = key.Pack == "" && key.Patch == "" && key.Asset == "";
            var lane = plain ? key.Phase switch
            {
                "token-text" => tokenLane, "condition" => conditionLane,
                "context-update" => contextLane, _ => null
            } : null;
            if (lane is { } fast)
            {
                fast.Phase.Total.Add(elapsed, error);
                fast.Row.Add(elapsed, error);
                return;
            }
            string name = Budgets.ContainsKey(key.Phase) ? key.Phase : "other";
            if (!phases.TryGetValue(name, out var phase)) phases.Add(name, phase = new());
            phase.Total.Add(elapsed, error);
            if (!rows.TryGetValue(key, out var row))
            {
                if (rows.Count >= limit || (partitioned && phase.Distinct >= Budgets[name]))
                {
                    overflow.Add(elapsed, error);
                    phase.Overflow.Add(elapsed, error);
                    Include(key, elapsed, selfTicks ?? elapsed, depth, true, error);
                    return;
                }
                rows.Add(key, row = new());
                phase.Distinct++;
            }
            row.Add(elapsed, error);
            if (plain)
            {
                if (key.Phase == "token-text") tokenLane = (phase, row);
                else if (key.Phase == "condition") conditionLane = (phase, row);
                else if (key.Phase == "context-update") contextLane = (phase, row);
            }
            Include(key, elapsed, selfTicks ?? elapsed, depth, false, error);
        }
    }

    private static object IncludeReport(IncludeSample p) => new { pack = p.Key.Pack, patch = p.Key.Patch,
        asset = p.Key.Asset, totalMs = Ms(p.Ticks), selfMs = Ms(p.SelfTicks), depth = p.Depth,
        overflow = p.Overflow, error = p.Error };
    private static double Ms(long ticks) => Math.Round(ticks * 1000d / Stopwatch.Frequency, 3);
    internal object Report() => Capture()();
    internal Func<object> Capture()
    {
        lock (gate)
        {
            // Copy primitive counters under the lock; sorting and JSON work can run
            // later on the report worker without blocking profiling.
            var detail = rows.Select(p => (p.Key, p.Value.Calls, p.Value.Ticks, p.Value.Maximum, p.Value.Errors)).ToArray();
            var totals = phases.Select(p => (Phase: p.Key, p.Value.Distinct, p.Value.Total.Calls,
                p.Value.Total.Ticks, p.Value.Total.Maximum, p.Value.Total.Errors,
                OverflowCalls: p.Value.Overflow.Calls, OverflowTicks: p.Value.Overflow.Ticks)).ToArray();
            var includes = slowIncludes.UnorderedItems.Select(p => p.Element).ToArray();
            var selfIncludes = slowSelfIncludes.UnorderedItems.Select(p => p.Element).ToArray();
            long calls = overflow.Calls, ticks = overflow.Ticks, errors = overflow.Errors, max = overflow.Maximum;
            return () => new
            {
                limit, partitioned, distinct = detail.Length, overflowCalls = calls, overflowMs = Ms(ticks),
                overflowErrors = errors, overflowMaxMs = Ms(max),
                phases = totals.Select(p => new { phase = p.Phase, limit = partitioned ? Budgets[p.Phase] : limit,
                    distinct = p.Distinct, calls = p.Calls, totalMs = Ms(p.Ticks), maxMs = Ms(p.Maximum),
                    errors = p.Errors, overflowCalls = p.OverflowCalls, overflowMs = Ms(p.OverflowTicks) }).ToArray(),
                slowIncludeLimit = SlowIncludeLimit,
                slowIncludes = includes.OrderByDescending(p => p.Ticks).Select(IncludeReport).ToArray(),
                slowSelfIncludes = selfIncludes.OrderByDescending(p => p.SelfTicks).Select(IncludeReport).ToArray(),
                rows = detail.OrderByDescending(p => p.Ticks).ThenBy(p => p.Key.Phase, StringComparer.Ordinal)
                    .Select(p => new { phase = p.Key.Phase, pack = p.Key.Pack, patch = p.Key.Patch, asset = p.Key.Asset,
                        calls = p.Calls, totalMs = Ms(p.Ticks), maxMs = Ms(p.Maximum), errors = p.Errors }).ToArray()
            };
        }
    }
}

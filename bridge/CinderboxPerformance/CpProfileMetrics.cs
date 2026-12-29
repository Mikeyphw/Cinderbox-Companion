using System.Diagnostics;

namespace CinderboxPerformance;

internal readonly record struct CpProfileKey(string Phase, string Pack, string Patch, string Asset);
internal sealed class CpProfileMetrics(int limit = 2048)
{
    private sealed class Counter { internal long Calls, Ticks, Maximum, Errors; }
    private readonly Dictionary<CpProfileKey, Counter> rows = new();
    private readonly Counter overflow = new();
    private readonly object gate = new();

    internal void Record(CpProfileKey key, long elapsed, bool error)
    {
        lock (gate)
        {
            if (!rows.TryGetValue(key, out var row))
            {
                if (rows.Count >= limit) row = overflow;
                else rows.Add(key, row = new());
            }
            elapsed = Math.Max(0, elapsed);
            row.Calls++;
            row.Ticks += elapsed;
            row.Maximum = Math.Max(row.Maximum, elapsed);
            if (error) row.Errors++;
        }
    }

    private static double Ms(long ticks) => Math.Round(ticks * 1000d / Stopwatch.Frequency, 3);
    internal object Report()
    {
        lock (gate)
            return new
            {
                limit, distinct = rows.Count, overflowCalls = overflow.Calls, overflowMs = Ms(overflow.Ticks),
                overflowErrors = overflow.Errors, overflowMaxMs = Ms(overflow.Maximum),
                rows = rows.OrderByDescending(p => p.Value.Ticks).ThenBy(p => p.Key.Phase, StringComparer.Ordinal)
                    .Select(p => new { phase = p.Key.Phase, pack = p.Key.Pack, patch = p.Key.Patch, asset = p.Key.Asset,
                        calls = p.Value.Calls, totalMs = Ms(p.Value.Ticks), maxMs = Ms(p.Value.Maximum), errors = p.Value.Errors }).ToArray()
            };
    }
}

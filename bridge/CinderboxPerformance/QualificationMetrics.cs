using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace CinderboxPerformance;

// Fixed-size histogram: no allocations or sorting on the per-frame hot path.
// Percentiles are upper bounds rounded to 1 ms; values above 1000 ms share the overflow bin.
internal sealed class QualificationHistogram
{
    private readonly long[] bins = new long[1002];
    private long samples, over33, over50, over100, over1000;
    private double sum, maximum;
    internal void Record(double ms)
    {
        if (!double.IsFinite(ms) || ms <= 0) return;
        bins[ms > 1000 ? 1001 : (int)Math.Ceiling(ms)]++;
        samples++; sum += ms; maximum = Math.Max(maximum, ms);
        if (ms > 33.333) over33++;
        if (ms > 50) over50++;
        if (ms > 100) over100++;
        if (ms > 1000) over1000++;
    }
    private double? Percentile(double fraction)
    {
        if (samples == 0) return null;
        long rank = (long)Math.Ceiling(samples*fraction), cumulative = 0;
        for (int i = 1; i < bins.Length; i++)
        {
            cumulative += bins[i];
            if (cumulative >= rank) return i == 1001 ? null : i;
        }
        return null;
    }
    internal object Report() => new { samples, durationMs = Math.Round(sum, 3),
        meanMs = samples == 0 ? (double?)null : Math.Round(sum/samples, 3),
        p50MsUpper = Percentile(0.50), p95MsUpper = Percentile(0.95), p99MsUpper = Percentile(0.99),
        maxMs = Math.Round(maximum, 3), over33, over50, over100, over1000 };
}

internal sealed class QualificationTrace
{
    private const int Limit = 4096;
    private readonly HashSet<string> names = new(StringComparer.OrdinalIgnoreCase);
    private long ready, invalidations, invalidatedAssets;
    private bool truncated;
    internal void Ready(string name)
    {
        lock (names)
        {
            ready++;
            if (name.Length > 2048) { truncated = true; return; }
            if (names.Count < Limit) names.Add(name);
            else if (!names.Contains(name)) truncated = true;
        }
    }
    internal void Invalidated(int count) { lock (names) { invalidations++; invalidatedAssets += count; } }
    internal object Report() => Capture()();
    internal Func<object> Capture()
    {
        lock (names)
        {
            var snapshot = names.ToArray();
            long r = ready, i = invalidations, a = invalidatedAssets;
            bool t = truncated;
            return () => new { ready = r, invalidations = i, invalidatedAssets = a, distinct = snapshot.Length, truncated = t,
                nameSetSha256 = Fingerprint(snapshot.Select(n => n.ToUpperInvariant())) };
        }
    }
    internal static string Fingerprint(IEnumerable<string> entries)
    {
        // Length-safe JSON array, deterministic ordering; no names in report.
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(
            JsonSerializer.Serialize(entries.OrderBy(x => x, StringComparer.Ordinal).ToArray())))).ToLowerInvariant();
    }
}

internal static class QualificationFiles
{
    internal static void Write(string path, object value)
    {
        string dir = Path.GetDirectoryName(path)!;
        Directory.CreateDirectory(dir);
        string temp = path + ".tmp";
        try
        {
            File.WriteAllText(temp, JsonSerializer.Serialize(value, new JsonSerializerOptions { WriteIndented = true }));
            File.Move(temp, path, overwrite: true);
        }
        finally { if (File.Exists(temp)) File.Delete(temp); }
        // Each recorder owns only its own report prefix.
        string prefix = Path.GetFileName(path).StartsWith("cp09-", StringComparison.Ordinal) ? "cp09" : "cp07";
        foreach (var file in new DirectoryInfo(dir).GetFiles(prefix + "-*.json")
            .OrderByDescending(f => f.LastWriteTimeUtc).ThenByDescending(f => f.Name, StringComparer.Ordinal).Skip(24))
            if (file.FullName != path) file.Delete();
    }
}


// Single background writer, with at most one pending immutable snapshot.
// Replacing an unwritten checkpoint is intentional: each checkpoint is cumulative.
// Stop/unsubscribe must not cancel the final queued report.
internal sealed class QualificationWriter(string path, Action<Exception> failed)
{
    private readonly object gate = new();
    private Func<object>? pending;
    private bool running;
    internal void Enqueue(object snapshot) => Enqueue(() => snapshot);
    internal void Enqueue(Func<object> snapshot)
    {
        lock (gate)
        {
            pending = snapshot;
            if (running) return;
            running = true;
            _ = Task.Run(Drain);
        }
    }
    private void Drain()
    {
        while (true)
        {
            Func<object> snapshot;
            lock (gate)
            {
                if (pending == null) { running = false; return; }
                snapshot = pending;
                pending = null;
            }
            try { QualificationFiles.Write(path, snapshot()); }
            catch (Exception ex) { try { failed(ex); } catch { } }
        }
    }
}

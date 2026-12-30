using System.Diagnostics;

namespace CinderboxPerformance;

// Repeat-only admission protects the hot set from a sequential Include scan.
// All state is per process, bounded, and independent of the persistent format.
internal sealed class CpAdaptiveReplayCache(int initialEntries = 128, int maxEntries = 1024,
    long initialBytes = 8L * 1024 * 1024, long maxBytes = 24L * 1024 * 1024, int historyLimit = 4096)
{
    private sealed record Entry(string Key, CpReplayTape Tape);
    private sealed record History(string Key, bool Rejected, int Observations, long DiskTicks, bool Attempted);
    private readonly object gate = new();
    private readonly Dictionary<string, LinkedListNode<Entry>> entries = new(StringComparer.Ordinal);
    private readonly LinkedList<Entry> lru = new();
    private readonly Dictionary<string, LinkedListNode<History>> history = new(StringComparer.Ordinal);
    private readonly LinkedList<History> recent = new();
    private int entryLimit = Math.Clamp(initialEntries, 1, maxEntries);
    private long byteLimit = Math.Clamp(initialBytes, 1, maxBytes);
    private bool enabled;
    private long bytes, hits, misses, firstSeen, repeatSeen, rejected, suppressed, promotions, evictions, growths;
    private long diskTicks, deferredCheap, deferredBudget, attempts, alreadyAttempted;
    private static readonly long AdmissionBudgetTicks = Stopwatch.Frequency * 300 / 1000;
    private static readonly long ExpensiveReadTicks = Math.Max(1, Stopwatch.Frequency / 1000);
    private static readonly long CheapReadTicks = Math.Max(1, Stopwatch.Frequency / 10000);

    internal void SetEnabled(bool value)
    {
        lock (gate)
        {
            enabled = value;
            if (!value)
            {
                entries.Clear(); lru.Clear(); history.Clear(); recent.Clear(); bytes = 0;
                entryLimit = Math.Clamp(initialEntries, 1, maxEntries);
                byteLimit = Math.Clamp(initialBytes, 1, maxBytes);
            }
        }
    }

    internal bool TryGet(string key, out CpReplayTape? tape)
    {
        lock (gate)
        {
            tape = null;
            if (!enabled) return false;
            if (!entries.TryGetValue(key, out var node)) { misses++; return false; }
            hits++; tape = node.Value.Tape;
            lru.Remove(node); lru.AddFirst(node);
            return true;
        }
    }

    // Call only after the existing disk checksum/shape validation succeeds.
    internal bool ShouldQualify(string key, long verifiedDiskTicks, long spentAdmissionTicks)
    {
        lock (gate)
        {
            if (!enabled || entries.ContainsKey(key)) return false;
            verifiedDiskTicks = Math.Max(0, verifiedDiskTicks);
            diskTicks += verifiedDiskTicks;
            if (!history.TryGetValue(key, out var node))
            {
                firstSeen++;
                Remember(new History(key, false, 1, verifiedDiskTicks, false));
                return false;
            }
            recent.Remove(node); recent.AddFirst(node);
            if (node.Value.Rejected) { suppressed++; return false; }
            if (node.Value.Attempted) { alreadyAttempted++; return false; }
            repeatSeen++;
            var seen = node.Value with { Observations = node.Value.Observations + 1, DiskTicks = node.Value.DiskTicks + verifiedDiskTicks };
            node.Value = seen;
            // Expensive disk work qualifies on the second encounter; ordinary reads on
            // the third, very cheap reads only on the fifth. No parity work for one-offs.
            long average = seen.DiskTicks / seen.Observations;
            int required = average >= ExpensiveReadTicks ? 2 : average >= CheapReadTicks ? 3 : 5;
            if (seen.Observations < required) { deferredCheap++; return false; }
            // Soft elapsed-work budget: do not begin another qualification after 300 ms.
            // One in-flight candidate may overshoot; the per-candidate cap still applies.
            if (spentAdmissionTicks >= AdmissionBudgetTicks) { deferredBudget++; return false; }
            node.Value = seen with { Attempted = true };
            attempts++;
            return true;
        }
    }

    internal long CandidateBudget => Math.Min(maxBytes, 4L * 1024 * 1024);

    // Only after exact legacy model comparison, never from an unverified source.
    internal bool Promote(string key, CpReplayTape tape)
    {
        lock (gate)
        {
            if (!enabled || tape.EstimatedBytes > CandidateBudget) return false;
            if (!history.TryGetValue(key, out var seen) || seen.Value.Rejected || !seen.Value.Attempted) return false;
            if (entries.TryGetValue(key, out var old)) Remove(old);
            // Grow only when verified repeat work warrants it; hard caps are fixed.
            bool grew = false;
            while (entries.Count >= entryLimit && entryLimit < maxEntries)
            { entryLimit = Math.Min(maxEntries, entryLimit * 2); grew = true; }
            while (bytes > byteLimit - tape.EstimatedBytes && byteLimit < maxBytes)
            { byteLimit = Math.Min(maxBytes, byteLimit * 2); grew = true; }
            if (grew) growths++;
            if (tape.EstimatedBytes > byteLimit) return false;
            while (lru.Last is { } tail && (entries.Count >= entryLimit || bytes > byteLimit - tape.EstimatedBytes))
            { Remove(tail); evictions++; }
            entries.Add(key, lru.AddFirst(new Entry(key, tape)));
            bytes += tape.EstimatedBytes; promotions++;
            return true;
        }
    }

    // Suppress repeatedly failing plans within bounded session history, without
    // modifying CP10's persistent positive/negative records.
    internal void Reject(string key)
    {
        lock (gate)
        {
            if (entries.TryGetValue(key, out var node)) Remove(node);
            if (enabled) { rejected++; Remember(new History(key, true, 0, 0, true)); }
        }
    }
    private void Remember(History item)
    {
        if (historyLimit <= 0) return;
        if (history.Remove(item.Key, out var old)) recent.Remove(old);
        while (history.Count >= historyLimit && recent.Last is { } tail)
        { history.Remove(tail.Value.Key); recent.Remove(tail); }
        history.Add(item.Key, recent.AddFirst(item));
    }
    private void Remove(LinkedListNode<Entry> node)
    { entries.Remove(node.Value.Key); lru.Remove(node); bytes -= node.Value.Tape.EstimatedBytes; }

    internal (int Count, long EstimatedBytes, long Evictions, bool Enabled) Snapshot()
    { lock (gate) return (entries.Count, bytes, evictions, enabled); }
    internal object Report()
    {
        lock (gate) return new { enabled, hits, misses, firstSeen, repeatSeen, rejected, suppressed, promotions,
            evictions, growths, entries = entries.Count, estimatedBytes = bytes, entryLimit, byteLimit,
            maxEntries, maxBytes, historyEntries = history.Count, historyLimit, attempts, alreadyAttempted, deferredCheap, deferredBudget,
            verifiedDiskMs = Math.Round(diskTicks * 1000d / Stopwatch.Frequency, 3), admissionBudgetMs = 300 };
    }
}

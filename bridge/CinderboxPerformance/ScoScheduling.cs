using System.Diagnostics;

namespace CinderboxPerformance;

// The game thread only observes immutable strings and enqueues bounded work.
// One consumer owns the compiler, disk store, graph and report serialization.
internal sealed class ScoAnalysisQueue(int capacity = 2048, long byteLimit = 64L * 1024 * 1024)
{
    internal sealed record Job(string Key, string Identity, string Source, bool Root, int Priority, long Sequence)
    {
        internal long Bytes => 2L * Source.Length + 2L * (Key.Length + Identity.Length) + 256;
    }
    private readonly object gate = new();
    private readonly Dictionary<string, Job> pending = new(StringComparer.Ordinal);
    private readonly SortedSet<Job> order = new(Comparer<Job>.Create((a, b) =>
    {
        int priority = b.Priority.CompareTo(a.Priority);
        return priority != 0 ? priority : a.Sequence.CompareTo(b.Sequence);
    }));
    private long bytes, sequence, accepted, replaced, dropped, highWater, taken;
    private bool closed;

    internal bool Offer(string key, string identity, string source, bool root, long nativeTicks)
    {
        // Roots and expensive reads dominate small one-shot reads; age breaks ties.
        int priority = (root ? 4 : 0) + (nativeTicks >= Stopwatch.Frequency / 100 ? 4 : 0)
            + (source.Length >= 65536 ? 2 : source.Length >= 16384 ? 1 : 0);
        lock (gate)
        {
            if (closed) return false;
            var job = new Job(key, identity, source, root, priority, ++sequence);
            if (pending.TryGetValue(key, out var old))
            {
                if (old.Source == source && old.Identity == identity && old.Root == root) { replaced++; return true; }
                Remove(old); replaced++;
            }
            if (job.Bytes > byteLimit || capacity < 1) { dropped++; return false; }
            while (pending.Count >= capacity || bytes + job.Bytes > byteLimit)
            {
                var victim = order.Max;
                if (victim == null || victim.Priority > job.Priority) { dropped++; return false; }
                Remove(victim); dropped++;
            }
            pending.Add(key, job); order.Add(job); bytes += job.Bytes; accepted++;
            highWater = Math.Max(highWater, bytes);
            return true;
        }
    }

    private void Remove(Job job)
    { pending.Remove(job.Key); order.Remove(job); bytes -= job.Bytes; }

    internal bool TryTake(out Job? job)
    {
        lock (gate)
        {
            job = order.Min;
            if (closed || job == null) return false;
            Remove(job); taken++; return true;
        }
    }

    internal void Close()
    {
        lock (gate) { closed = true; pending.Clear(); order.Clear(); bytes = 0; }
    }
    internal object Report()
    {
        lock (gate) return new { pending = pending.Count, bytes, accepted, replaced, dropped, taken, highWater, capacity, byteLimit };
    }
}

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
    private Job? inFlight;
    private bool inFlightSuperseded;

    internal bool Offer(string key, string identity, string source, bool root, long nativeTicks)
    {
        // Roots and expensive reads dominate small one-shot reads; age breaks ties.
        int priority = (root ? 4 : 0) + (nativeTicks >= Stopwatch.Frequency / 100 ? 4 : 0)
            + (source.Length >= 65536 ? 2 : source.Length >= 16384 ? 1 : 0);
        lock (gate)
        {
            if (closed) return false;
            var job = new Job(key, identity, source, root, priority, ++sequence);
            if (inFlight is { } current && current.Key == key && current.Source == source && current.Identity == identity &&
                current.Root == root && !pending.ContainsKey(key)) { replaced++; return true; }
            if (inFlight?.Key == key) inFlightSuperseded = true;
            pending.TryGetValue(key, out var old);
            if (old != null && old.Source == source && old.Identity == identity && old.Root == root)
            {
                if (priority > old.Priority)
                { Remove(old); job = old with { Priority = priority }; pending.Add(key, job); order.Add(job); bytes += job.Bytes; }
                replaced++; return true;
            }
            if (job.Bytes > byteLimit || capacity < 1)
            { if (old != null) Remove(old); dropped++; return false; }

            // Reserve capacity before mutating unrelated entries. Failed admission
            // must not evict several other jobs and then discover it cannot fit.
            var victims = new List<Job>();
            int remaining = pending.Count - (old == null ? 0 : 1);
            long remainingBytes = bytes - (old?.Bytes ?? 0);
            foreach (var victim in order.Reverse())
            {
                if (remaining < capacity && remainingBytes + job.Bytes <= byteLimit) break;
                if (ReferenceEquals(victim, old)) continue;
                if (victim.Priority > job.Priority) break;
                victims.Add(victim); remaining--; remainingBytes -= victim.Bytes;
            }
            if (old != null) { Remove(old); replaced++; }
            if (remaining >= capacity || remainingBytes + job.Bytes > byteLimit) { dropped++; return false; }
            foreach (var victim in victims) { Remove(victim); dropped++; }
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
            Remove(job); inFlight = job; inFlightSuperseded = false; taken++; return true;
        }
    }

    internal bool Complete(Job job)
    {
        lock (gate)
        {
            bool current = ReferenceEquals(inFlight, job) && !inFlightSuperseded;
            if (ReferenceEquals(inFlight, job)) { inFlight = null; inFlightSuperseded = false; }
            return current && !closed && !pending.ContainsKey(job.Key);
        }
    }

    // Throttle expensive jobs and recent native reads more than idle work.
    internal static int YieldMs(long jobTicks, long sinceNativeTicks)
    {
        int cost = (int)Math.Clamp(jobTicks * 1000d / Stopwatch.Frequency, 0, 100);
        bool busy = sinceNativeTicks < Stopwatch.Frequency / 4;
        return Math.Clamp(busy ? cost * 2 + 2 : cost / 4 + 1, 1, 100);
    }

    internal void Close()
    {
        lock (gate) { closed = true; pending.Clear(); order.Clear(); inFlight = null; bytes = 0; }
    }
    internal object Report()
    {
        lock (gate) return new { pending = pending.Count, bytes, accepted, replaced, dropped, taken, highWater, capacity, byteLimit };
    }
}

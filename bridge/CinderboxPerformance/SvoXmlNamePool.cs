using System.Xml;

namespace CinderboxPerformance;

// One-use native NameTables. The worker owns the temporary table while adding
// names, then publishes only a matching epoch/revision. Native Take never waits
// for XML atomization, and a consumed table is never returned.
internal sealed class SvoXmlNamePool(int capacity = 8192)
{
    private readonly object gate = new();
    private readonly HashSet<string> set = new(StringComparer.Ordinal);
    private readonly List<string> names = [];
    private NameTable? building, ready;
    private int offset, activeBuilder;
    private long epoch = -1, revision, hits, misses, builds, discarded;
    internal void Observe(IEnumerable<string> literals, long generation)
    {
        // Metadata extraction and enumeration occur outside the publication lock.
        foreach (string name in literals)
        {
            if (name == null || name.Length > 256) continue;
            lock (gate)
            {
                if (generation < epoch) return;
                Advance(generation);
                if (names.Count >= capacity) return;
                if (!set.Add(name)) continue;
                names.Add(name); revision++;
                // A new literal invalidates any in-flight result. The worker
                // discards its local table after seeing the changed revision.
                if (ready != null || building != null) discarded++;
                ready = building = null; offset = 0;
            }
        }
    }
    private void Advance(long generation)
    {
        if (generation == epoch) return;
        if (ready != null || building != null) discarded++;
        epoch = generation; revision++; ready = building = null; offset = 0;
    }

    internal bool NeedsBuild(long generation)
    { lock (gate) return generation >= epoch && names.Count > 0 && (generation != epoch || ready == null); }

    internal void BuildStep(long generation, int budget = 64, CancellationToken token = default)
    {
        if (budget <= 0 || token.IsCancellationRequested || Interlocked.Exchange(ref activeBuilder,1) != 0) return;
        try
        {
            string[] chunk; int start; long version;
            NameTable? table;
            lock (gate)
            {
                if (generation < epoch) return;
                Advance(generation);
                if (ready != null || names.Count == 0) return;
                start = offset; version = revision; table = building;
                chunk = names.GetRange(start,Math.Min(Math.Min(budget,256),names.Count-start)).ToArray();
                building = null; // exclusively owned by this worker until publication
            }
            table ??= new NameTable();
            int added = 0;
            foreach (var name in chunk)
            {
                if (token.IsCancellationRequested) break;
                table.Add(name); added++;
            }
            lock (gate)
            {
                if (generation != epoch || version != revision || token.IsCancellationRequested)
                {
                    // If the revision is unchanged, the partial prefix is safe
                    // to discard and rebuild, but never retain an invalid offset.
                    if (generation == epoch && version == revision) offset = 0;
                    discarded++; return;
                }
                offset = start+added;
                if (offset == names.Count) { ready = table; builds++; }
                else building = table;
            }
        }
        catch
        {
            lock (gate) { building = null; offset = 0; discarded++; }
            throw;
        }
        finally { Volatile.Write(ref activeBuilder,0); }
    }
    internal NameTable Take(long generation)
    {
        lock (gate)
        {
            if (generation < epoch) { misses++; return new NameTable(); }
            Advance(generation);
            if (ready == null) { misses++; return new NameTable(); }
            var table = ready; ready = null; offset = 0; hits++;
            return table;
        }
    }
    internal object Report()
    { lock (gate) return new { names = names.Count, hits, misses, builds, discarded, ready = ready != null, epoch, revision }; }
}

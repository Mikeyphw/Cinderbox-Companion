using System.Xml;

namespace CinderboxPerformance;

// One-use native NameTables prepared under a bounded title-screen budget.
// A consumed table is never returned: readers may retain it and NameTable
// is not thread-safe. Adding names before parsing does not change XML values.
internal sealed class SvoXmlNamePool(int capacity = 8192)
{
    private readonly object gate = new();
    private readonly HashSet<string> set = new(StringComparer.Ordinal);
    private readonly List<string> names = [];
    private NameTable? building, ready;
    private int offset;
    private long epoch = -1, hits, misses, builds, discarded;
    internal void Observe(IEnumerable<string> literals, long generation)
    {
        lock (gate)
        {
            if (generation < epoch) return;
            Advance(generation);
            foreach (string name in literals)
            {
                if (names.Count >= capacity) break;
                if (name == null || name.Length > 256 || !set.Add(name)) continue;
                names.Add(name);
                if (ready != null) { building = ready; ready = null; }
            }
        }
    }
    private void Advance(long generation)
    {
        if (generation == epoch) return;
        if (ready != null || building != null) discarded++;
        epoch = generation; ready = building = null; offset = 0;
    }
    internal void BuildStep(long generation, int budget = 64)
    {
        lock (gate)
        {
            if (generation < epoch) return;
            Advance(generation);
            if (ready != null || names.Count == 0 || budget <= 0) return;
            building ??= new NameTable();
            int end = Math.Min(names.Count, offset + budget);
            for (; offset < end; offset++) building.Add(names[offset]);
            if (offset == names.Count) { ready = building; building = null; builds++; }
        }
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
    { lock (gate) return new { names = names.Count, hits, misses, builds, discarded, ready = ready != null, epoch }; }
}

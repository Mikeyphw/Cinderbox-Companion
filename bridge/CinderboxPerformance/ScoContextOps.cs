namespace CinderboxPerformance;

// Consume CP's live changed-token index and pending set, never a cached
// patch list. Preserve CP's reference identity and insertion order, and do
// not skip newly pending patches or widen/change a native update rate.
internal static class ScoContextOps
{
    private static long selections, tokenBuckets, duplicates, selected, pending, fallbacks;
    internal static HashSet<T>? Select<T>(Dictionary<string, HashSet<T>> index, HashSet<T> pendingPatches,
        IEnumerable<string> changedTokens, int type, Func<T, int> rate, Func<T, bool> qualified) where T : class
    {
        var result = new HashSet<T>(ReferenceEqualityComparer.Instance);
        foreach (string token in changedTokens)
        {
            if (!index.TryGetValue(token, out var affected)) continue;
            Interlocked.Increment(ref tokenBuckets);
            if (type == -1)
            {
                // All: native does not read UpdateRate. Union in the same order.
                result.UnionWith(affected);
                continue;
            }
            foreach (T patch in affected)
            {
                if (!qualified(patch)) { Interlocked.Increment(ref fallbacks); return null; }
                // The exact native getter is a plain field read. A patch already
                // admitted during this synchronous selection need not be tested twice.
                if (result.Contains(patch)) { Interlocked.Increment(ref duplicates); continue; }
                if ((rate(patch) & type) == type) result.Add(patch);
            }
        }
        result.UnionWith(pendingPatches);
        Interlocked.Increment(ref selections);
        Interlocked.Add(ref pending, pendingPatches.Count);
        Interlocked.Add(ref selected, result.Count);
        return result;
    }
    internal static object Report() => new { selections, tokenBuckets, duplicates, selected, pending, fallbacks };
}

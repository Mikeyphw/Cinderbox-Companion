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
        long localBuckets = 0, localDuplicates = 0;
        // Per-selection only: rejected rates are immutable for qualified native
        // auto-property getters during this synchronous native selection.
        HashSet<T>? rejected = null;
        foreach (string token in changedTokens)
        {
            if (!index.TryGetValue(token, out var affected)) continue;
            localBuckets++;
            if (type == -1)
            {
                // All: native does not read UpdateRate. Union in the same order.
                result.UnionWith(affected);
                continue;
            }
            foreach (T patch in affected)
            {
                // Already-admitted references have already passed native type
                // qualification. Avoid a second type lookup and atomic updates.
                if (result.Contains(patch) || rejected?.Contains(patch) == true) { localDuplicates++; continue; }
                if (!qualified(patch)) { Interlocked.Increment(ref fallbacks); return null; }
                if ((rate(patch) & type) == type) result.Add(patch);
                else (rejected ??= new(ReferenceEqualityComparer.Instance)).Add(patch);
            }
        }
        result.UnionWith(pendingPatches);
        Interlocked.Add(ref tokenBuckets, localBuckets);
        Interlocked.Add(ref duplicates, localDuplicates);
        Interlocked.Increment(ref selections);
        Interlocked.Add(ref pending, pendingPatches.Count);
        Interlocked.Add(ref selected, result.Count);
        return result;
    }
    internal static object Report() => new { selections, tokenBuckets, duplicates, selected, pending, fallbacks };
}

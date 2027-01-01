using System.Collections;

namespace CinderboxPerformance;

// The native condition parser orders HasMod checks first (including immutable
// before dynamic ones). Compile the stable permutation of rank positions, not
// conditions, token results, local bindings, or required-mod authorization.
internal static class ScoConstructionPlans
{
    private readonly record struct Shape(ulong Low, ulong High, int Count);
    private static readonly object Gate = new();
    private static readonly Dictionary<Shape, byte[]> Plans = new();
    private static long hits, misses, fallbacks, ordered, identity;
    internal static IOrderedEnumerable<KeyValuePair<string, string?>> Order(
        IEnumerable<KeyValuePair<string, string?>> source, Func<KeyValuePair<string, string?>, int> selector,
        bool qualified)
        => qualified ? new Ordered(source, selector) : source.OrderBy(selector);

    private sealed class Ordered(IEnumerable<KeyValuePair<string, string?>> source, Func<KeyValuePair<string, string?>, int> selector)
        : IOrderedEnumerable<KeyValuePair<string, string?>>
    {
        public IEnumerator<KeyValuePair<string, string?>> GetEnumerator() => Enumerate(source, selector).GetEnumerator();
        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
        public IOrderedEnumerable<KeyValuePair<string, string?>> CreateOrderedEnumerable<TKey>(
            Func<KeyValuePair<string, string?>, TKey> keySelector, IComparer<TKey>? comparer, bool descending)
            => source.OrderBy(selector).CreateOrderedEnumerable(keySelector, comparer, descending);
    }
    private static IEnumerable<KeyValuePair<string, string?>> Enumerate(
        IEnumerable<KeyValuePair<string, string?>> source, Func<KeyValuePair<string, string?>, int> selector)
    {
        var rows = source.ToArray();
        if (rows.Length == 0) return rows;
        if (rows.Length > 64)
        { Interlocked.Increment(ref fallbacks); return rows.OrderBy(selector); }
        int[] ranks = new int[rows.Length];
        ulong lo = 0, hi = 0;
        bool valid = true, sorted = true;
        for (int i = 0; i < rows.Length; i++)
        {
            int rank = ranks[i] = selector(rows[i]); // once, in native enumeration order
            if (rank is < 1 or > 3) valid = false;
            if (i > 0 && rank < ranks[i - 1]) sorted = false;
            if (i < 32) lo |= ((ulong)rank & 3) << (i * 2);
            else hi |= ((ulong)rank & 3) << ((i - 32) * 2);
        }
        Interlocked.Increment(ref ordered);
        if (sorted) { Interlocked.Increment(ref identity); return rows; }
        if (!valid)
        {
            Interlocked.Increment(ref fallbacks);
            return Enumerable.Range(0, rows.Length).OrderBy(i => ranks[i]).Select(i => rows[i]);
        }
        byte[] plan;
        lock (Gate)
        {
            var key = new Shape(lo, hi, rows.Length);
            if (Plans.TryGetValue(key, out var saved)) { hits++; plan = saved; }
            else
            {
                misses++;
                plan = new byte[rows.Length];
                int at = 0;
                for (int rank = 1; rank <= 3; rank++)
                    for (int i = 0; i < ranks.Length; i++)
                        if (ranks[i] == rank) plan[at++] = (byte)i;
                if (Plans.Count >= 1024) Plans.Clear();
                Plans.Add(key, plan);
            }
        }
        var result = new KeyValuePair<string, string?>[rows.Length];
        for (int i = 0; i < result.Length; i++) result[i] = rows[plan[i]];
        return result;
    }
    internal static object Report()
    { lock (Gate) return new { hits, misses, fallbacks, ordered, identity, entries = Plans.Count }; }
}

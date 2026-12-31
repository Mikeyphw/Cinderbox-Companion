using System.Reflection;
using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// Only the separately qualified scoped memo can reuse immutable condition results. Keep provider enumeration, normalization, readiness,
// condition state, short circuit and equality behavior with the original CP code.
internal static class CpEvaluationOps
{
    internal delegate bool ConditionMemoLookup(object actual, object expected, out bool result);
    internal static ConditionMemoLookup? ConditionMemoGet;
    internal static Action<object, object, bool>? ConditionMemoPut;
    internal static Func<object, bool>? ConditionMemoEligible;
    private static long conditions, joins, pendingIndexed, fusedQueries, patchIndexCopies, patchIndexFallbacks;
    private static class ConditionGetter<T, TSet> where TSet : IReadOnlySet<string>
    {
        internal static readonly Func<T, TSet> Get = typeof(T).GetProperty("CurrentValues",
            BindingFlags.Public | BindingFlags.Instance)!.GetMethod!.CreateDelegate<Func<T, TSet>>();
    }

    internal static bool AnyCondition<T, TSet>(IEnumerable<string> values, T condition) where TSet : IReadOnlySet<string>
    {
        ArgumentNullException.ThrowIfNull(values, "source");
        Interlocked.Increment(ref conditions);
        // Only the qualified runtime supplies a scoped memo, and only exact
        // immutable sets are admitted. Unknown sets retain live native reads.
        if (ConditionMemoEligible?.Invoke(values) == true && ConditionMemoGet is { } lookup && ConditionMemoPut is { } put)
        {
            var expected = ConditionGetter<T, TSet>.Get(condition);
            if (lookup(values, expected, out bool cached)) return cached;
            bool result = false;
            foreach (string value in values)
                if (ConditionGetter<T, TSet>.Get(condition).Contains(value)) { result = true; break; }
            if (ReferenceEquals(expected, ConditionGetter<T, TSet>.Get(condition))) put(values, expected, result);
            return result;
        }
        // Read the live set for each value, just like the original bound predicate.
        foreach (string value in values)
            if (ConditionGetter<T, TSet>.Get(condition).Contains(value)) return true;
        return false;
    }

    internal static string JoinValues(IEnumerable<string> values)
    {
        ArgumentNullException.ThrowIfNull(values, "source");
        Interlocked.Increment(ref joins);
        // Keep CopyTo semantics of unknown custom collections; ordinary arrays and
        // lists can be joined directly, and lazy token providers are enumerated once.
        if (values is ICollection<string> && values.GetType() != typeof(string[]) && values.GetType() != typeof(List<string>))
            return string.Join(", ", values.ToArray());
        return string.Join(", ", values);
    }

    private static class PendingIndex<T>
    {
        // The immutable per-update array is the weak key. The set cannot outlive
        // its snapshot's lifetime (including across nested/reentrant updates).
        internal static readonly ConditionalWeakTable<T[], HashSet<T>> Index = new();
    }

    internal static bool PendingContains<T>(IEnumerable<T> source, T patch)
    {
        // Small snapshots don't justify a hash index. Large arrays are still
        // bounded; CP's own patch classes use stable default reference equality.
        if (source is not T[] { Length: >= 32 and <= 131072 } snapshot)
            return source.Contains(patch);
        var index = PendingIndex<T>.Index.GetValue(snapshot, static array => new HashSet<T>(array));
        Interlocked.Increment(ref pendingIndexed);
        return index.Contains(patch);
    }

    internal static IEnumerable<TLoad> FilterLoaders<TPatch, TLoad>(IEnumerable<TPatch> source, Func<TPatch, bool> predicate)
    {
        ArgumentNullException.ThrowIfNull(source);
        ArgumentNullException.ThrowIfNull(predicate);
        Interlocked.Increment(ref fusedQueries);
        return EnumerateLoaders<TPatch, TLoad>(source, predicate);
    }

    private static IEnumerable<TLoad> EnumerateLoaders<TPatch, TLoad>(IEnumerable<TPatch> source, Func<TPatch, bool> predicate)
    {
        // Where precedes OfType: the predicate must run even for non-loaders.
        foreach (TPatch patch in source)
            if (predicate(patch) && patch is TLoad loader) yield return loader;
    }

    // CP LoadPatches constructs a fresh index path per patch. Preserve ordering
    // and array ownership while avoiding the Concat iterator and its bookkeeping.
    internal static int[] AppendPatchIndex(IEnumerable<int> source, IEnumerable<int> suffix)
    {
        if (source is not int[] parent)
        { Interlocked.Increment(ref patchIndexFallbacks); return source.Concat(suffix).ToArray(); }
        // CP's [index] is compiled as a singleton read-only collection on
        // current Roslyn. Accept its exact single-element contract as well.
        int index;
        if (suffix is int[] { Length: 1 } arr) index = arr[0];
        else if (suffix is IReadOnlyList<int> { Count: 1 } list) index = list[0];
        else if (suffix is IList<int> { Count: 1 } mutable) index = mutable[0];
        else { Interlocked.Increment(ref patchIndexFallbacks); return source.Concat(suffix).ToArray(); }
        var result = new int[checked(parent.Length + 1)];
        Array.Copy(parent, result, parent.Length);
        result[parent.Length] = index;
        Interlocked.Increment(ref patchIndexCopies);
        return result;
    }

    internal static object Report() => new
    {
        conditionScans = Interlocked.Read(ref conditions), tokenJoins = Interlocked.Read(ref joins),
        indexedPendingLookups = Interlocked.Read(ref pendingIndexed), fusedLoaderQueries = Interlocked.Read(ref fusedQueries), patchIndexCopies = Interlocked.Read(ref patchIndexCopies), patchIndexFallbacks = Interlocked.Read(ref patchIndexFallbacks)
    };
}

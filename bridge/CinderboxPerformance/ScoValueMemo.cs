namespace CinderboxPerformance;

// A native immutable snapshot is the dependency version. A provider write
// replaces that snapshot; no name-only or cross-scope dynamic values survive.
internal sealed class ScoValueMemo(int limit = 4096)
{
    private readonly Dictionary<object, Dictionary<object, object>> values = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<object, Dictionary<object, bool>> conditions = new(ReferenceEqualityComparer.Instance);
    private int pairs, entries;
    internal bool TryGet(object provider, object version, out object? value)
    { value = null; return values.TryGetValue(provider, out var row) && row.TryGetValue(version, out value); }
    internal void Put(object provider, object version, object value)
    {
        if (entries >= limit) return;
        if (!values.TryGetValue(provider, out var row)) values[provider] = row = new(ReferenceEqualityComparer.Instance);
        if (row.TryAdd(version, value)) entries++;
    }
    internal bool TryCondition(object actual, object expected, out bool match)
    { match = false; return conditions.TryGetValue(actual, out var row) && row.TryGetValue(expected, out match); }
    internal void PutCondition(object actual, object expected, bool match)
    {
        if (pairs >= limit) return;
        if (!conditions.TryGetValue(actual, out var row)) conditions[actual] = row = new(ReferenceEqualityComparer.Instance);
        if (row.TryAdd(expected, match)) pairs++;
    }
}

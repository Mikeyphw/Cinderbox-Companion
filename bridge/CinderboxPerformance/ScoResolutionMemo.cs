using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// A synchronous context-update-local positive identity memo. No token values,
// readiness, negative lookups, or references survive the scope.
internal sealed class ScoResolutionMemo(int limit = 8192)
{
    private readonly Dictionary<object, Dictionary<string, object>> contexts = new(ReferenceEqualityComparer.Instance);
    private long generation = -1;
    private int count;
    internal bool TryGet(object context, string name, long epoch, out object? token)
    {
        Refresh(epoch);
        token = null;
        return contexts.TryGetValue(context, out var map) && map.TryGetValue(name, out token);
    }
    internal void Put(object context, string name, object token, long epoch)
    {
        Refresh(epoch);
        if (count >= limit || name.Length > 256) return;
        if (!contexts.TryGetValue(context, out var map)) contexts[context] = map = new(StringComparer.Ordinal);
        if (map.TryAdd(name, token)) count++;
    }
    private void Refresh(long epoch)
    {
        if (generation == epoch) return;
        contexts.Clear(); count = 0; generation = epoch;
    }
}

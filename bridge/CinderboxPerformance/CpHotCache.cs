using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Session-only LRU of admitted include tokens. No path, pack or resolved patch objects
// are retained. The cost estimate bounds retained nodes and UTF-16 characters, not RSS.
internal sealed class CpHotCache(long budget = 8L * 1024 * 1024, int limit = 64)
{
    private sealed record Entry(string Key, JObject Token, long Cost);
    private readonly object gate = new();
    private readonly Dictionary<string, LinkedListNode<Entry>> entries = new(StringComparer.Ordinal);
    private readonly LinkedList<Entry> lru = new();
    private long used, evictions;
    private bool enabled;

    internal void SetEnabled(bool value)
    {
        lock (gate)
        {
            enabled = value;
            if (!value) { entries.Clear(); lru.Clear(); used = 0; }
        }
    }

    internal bool TryGet(string key, out JToken? token)
    {
        lock (gate)
        {
            token = null;
            if (!enabled || !entries.TryGetValue(key, out var node)) return false;
            // The stored tree never escapes, even through a converter.
            token = node.Value.Token.DeepClone();
            lru.Remove(node);
            lru.AddFirst(node);
            return true;
        }
    }

    // Only call with a checksum-verified disk token, prior to passing that token to
    // a serializer. Unsupported/oversized entries are simply not promoted.
    internal bool TryPromote(string key, JToken token)
    {
        lock (gate)
        {
            if (!enabled || token is not JObject obj || limit <= 0 || budget <= 0) return false;
            long cost = Estimate(obj, budget);
            if (cost > budget) return false;
            if (entries.TryGetValue(key, out var previous)) Remove(previous);
            while (lru.Last is { } tail && (entries.Count >= limit || used > budget - cost))
            {
                Remove(tail);
                evictions++;
            }
            var copy = (JObject)obj.DeepClone();
            var node = lru.AddFirst(new Entry(key, copy, cost));
            entries.Add(key, node);
            used += cost;
            return true;
        }
    }

    internal void Forget(string key)
    {
        lock (gate)
            if (entries.TryGetValue(key, out var node)) Remove(node);
    }

    private void Remove(LinkedListNode<Entry> node)
    {
        used -= node.Value.Cost;
        entries.Remove(node.Value.Key);
        lru.Remove(node);
    }

    private static long Estimate(JObject token, long budget)
    {
        // Generous accounting for node/container/list/dictionary overhead. Strings
        // are immutable, but charge each occurrence. Disk admission already bounds depth.
        long cost = 512;
        foreach (JToken node in token.DescendantsAndSelf())
        {
            cost += 256;
            if (node is JProperty property) cost += 2L * property.Name.Length;
            else if (node is JValue { Type: JTokenType.String, Value: string value }) cost += 2L * value.Length;
            else if (node is JValue scalar && scalar.Type is not (JTokenType.Integer or JTokenType.Float or JTokenType.Boolean or JTokenType.Null))
                return long.MaxValue;
            if (cost > budget) return cost;
        }
        return cost;
    }

    internal (int Count, long EstimatedBytes, long Evictions, bool Enabled) Snapshot()
    {
        lock (gate) return (entries.Count, used, evictions, enabled);
    }
}

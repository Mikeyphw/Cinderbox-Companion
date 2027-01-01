using System.Collections;
using System.Reflection;

namespace CinderboxPerformance;

// Stateless literal split and bounded memoization of successful *lexical strings*.
// Never retain CP token objects, PatchConfig, pack identities or evaluated values.
internal sealed class CpIncludeOps(int maxEntries = 1024, long maxBytes = 4 * 1024 * 1024)
{
    private const int MaxInput = 4096, MaxParts = 256;
    private readonly object gate = new();
    private sealed record Entry(string Key, string[] Parts, long Cost);
    private readonly Dictionary<string, LinkedListNode<Entry>> cache = new(StringComparer.Ordinal);
    private readonly LinkedList<Entry> lru = new();
    private bool enabled = true;
    private long bytes, hits, misses, literals, stores, evictions, rejected, validations;

    // Mirrors the pinned lexer's two shortcuts, then fuses Select/Where. A string
    // with no comma is never lexed by CP, even if it contains malformed braces.
    internal static bool IsLiteral(string input) => !input.Contains(',') || !input.Contains("{{", StringComparison.Ordinal);
    internal IEnumerable<string> Literal(string input)
    {
        Interlocked.Increment(ref literals);
        int start = 0;
        while (true)
        {
            int end = input.IndexOf(',', start);
            if (end < 0) end = input.Length;
            string part = input.Substring(start, end - start).Trim();
            if (part.Length != 0) yield return part;
            if (end == input.Length) yield break;
            start = end + 1;
        }
    }

    internal bool TryGet(string input, out IEnumerable<string>? result)
    {
        result = null;
        if (input.Length > MaxInput) { Interlocked.Increment(ref rejected); return false; }
        lock (gate)
        {
            if (!enabled || !cache.TryGetValue(input, out var node))
            { misses++; return false; }
            hits++;
            lru.Remove(node); lru.AddFirst(node);
            // Return an iterator rather than exposing the private array.
            result = Enumerate(node.Value.Parts);
            return true;
        }
    }
    private static IEnumerable<string> Enumerate(string[] parts)
    { foreach (string part in parts) yield return part; }

    // The original lazy enumerable runs at its original consumption point.
    // A partial or throwing enumeration never puts anything in the cache.
    internal IEnumerable<string> Capture(string input, IEnumerable<string> original)
    {
        if (input.Length > MaxInput)
        {
            foreach (string item in original) yield return item;
            yield break;
        }
        List<string>? parts = new();
        long cost = 256 + 2L * input.Length;
        foreach (string part in original)
        {
            if (parts != null)
            {
                cost += 64 + 2L * (part?.Length ?? 0);
                if (part == null || parts.Count >= MaxParts || cost > maxBytes) parts = null;
                else parts.Add(part);
            }
            yield return part!;
        }
        if (parts == null) { Interlocked.Increment(ref rejected); yield break; }
        lock (gate)
        {
            if (!enabled || maxEntries <= 0 || cost > maxBytes) yield break;
            if (cache.TryGetValue(input, out var existing)) Remove(existing);
            while (lru.Last is { } last && (cache.Count >= maxEntries || bytes > maxBytes - cost))
            { Remove(last); evictions++; }
            var node = lru.AddFirst(new Entry(input, parts.ToArray(), cost));
            cache.Add(input, node); bytes += cost; stores++;
        }
    }

    // Same reflection order and lazy validation as IncludePatch.GetInvalidFields;
    // metadata may be reused, values and IEnumerable contents must be read live.
    internal IEnumerable<string> InvalidFields(object content, PropertyInfo[] properties)
    {
        Interlocked.Increment(ref validations);
        foreach (var property in properties)
        {
            object? value = property.GetValue(content);
            if (value is IEnumerable list ? list.Cast<object>().Any() : value != null)
                yield return property.Name;
        }
    }

    internal IEnumerable<string> InvalidFieldsCompiled(object content, PropertyInfo[] properties, Func<object, object?>[] getters)
    {
        Interlocked.Increment(ref validations);
        for (int i = 0; i < properties.Length; i++)
        {
            object? value = getters[i](content);
            bool hasValue = value switch
            {
                null => false,
                string text => text.Length != 0,
                Array array => array.Length != 0,
                IEnumerable list => list.Cast<object>().Any(),
                _ => true
            };
            if (hasValue) yield return properties[i].Name;
        }
    }

    private void Remove(LinkedListNode<Entry> node)
    { cache.Remove(node.Value.Key); lru.Remove(node); bytes -= node.Value.Cost; }
    internal void Stop()
    { lock (gate) { enabled = false; cache.Clear(); lru.Clear(); bytes = 0; } }
    internal object Report()
    {
        lock (gate) return new { hits, misses, literalSplits = Interlocked.Read(ref literals), stores, evictions,
            rejected = Interlocked.Read(ref rejected), validations = Interlocked.Read(ref validations),
            entries = cache.Count, estimatedBytes = bytes, maxEntries, maxBytes };
    }
}

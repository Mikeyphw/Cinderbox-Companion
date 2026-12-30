using System.Diagnostics;
using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// Exact ordered structural keys, no per-lookup StringBuilder, concatenated
// string or retained native input set. Scope identity/epoch still isolate all
// dependency unions, including names containing separators and different case.
internal sealed class ScoDependencyCache
{
    internal readonly record struct Key(int Count, string? A = null, string? B = null, string? C = null,
        string? D = null, string? E = null, string? F = null, string? G = null, string? H = null)
    {
        internal long Bytes => 160 + 2L * ((A?.Length ?? 0) + (B?.Length ?? 0) + (C?.Length ?? 0) +
            (D?.Length ?? 0) + (E?.Length ?? 0) + (F?.Length ?? 0) + (G?.Length ?? 0) + (H?.Length ?? 0));
    }
    internal sealed class Scope
    {
        internal sealed record Entry(IReadOnlySet<string> Value, long Bytes, LinkedListNode<Key> Node);
        internal readonly Dictionary<Key, Entry> Entries = new();
        internal readonly LinkedList<Key> Lru = new();
        internal long Bytes, Epoch;
        internal int Capacity = 128;
        internal readonly Dictionary<Key, byte> Seen = new();
        internal int Mutations;
        internal void Clear() { Entries.Clear(); Lru.Clear(); Seen.Clear(); Bytes = 0; }
        internal void Remove(Key key)
        {
            if (Entries.Remove(key, out var old)) { Lru.Remove(old.Node); Bytes -= old.Bytes; }
        }
    }
    internal sealed record Request(Scope Scope, Key Key, long Epoch);
    private readonly ConditionalWeakTable<object, Scope> scopes = new();
    private long hits, misses, stores, invalidations, lookupTicks, evictions, staleWrites, admissionRefusals, growths;
    private readonly bool adaptive;
    internal ScoDependencyCache(bool adaptive = false) => this.adaptive = adaptive;
    private static bool TryKey(IReadOnlySet<string> names, out Key key)
    {
        key = new(names.Count);
        if (key.Count > 8) return false;
        int i = 0;
        foreach (string name in names)
        {
            if (name == null || name.Length > 256 || i >= key.Count) return false;
            key = i++ switch
            {
                0 => key with { A = name }, 1 => key with { B = name }, 2 => key with { C = name },
                3 => key with { D = name }, 4 => key with { E = name }, 5 => key with { F = name },
                6 => key with { G = name }, _ => key with { H = name }
            };
        }
        return i == key.Count;
    }

    internal bool TryGet(object context, IReadOnlySet<string> names, out IReadOnlySet<string>? value, out Request? request)
    {
        long start = Stopwatch.GetTimestamp();
        value = null; request = null;
        try
        {
            if (!TryKey(names, out var key)) return false;
            var scope = scopes.GetValue(context, static _ => new Scope());
            lock (scope)
            {
                if (scope.Mutations != 0) return false;
                if (scope.Entries.TryGetValue(key, out var entry))
                {
                    scope.Lru.Remove(entry.Node); scope.Lru.AddLast(entry.Node);
                    value = entry.Value; Interlocked.Increment(ref hits); return true;
                }
                Interlocked.Increment(ref misses);
                if (adaptive && !scope.Seen.Remove(key))
                {
                    if (scope.Seen.Count >= 4096) scope.Seen.Clear();
                    scope.Seen[key] = 1;
                    Interlocked.Increment(ref admissionRefusals);
                    return false;
                }
                request = new(scope, key, scope.Epoch);
                return false;
            }
        }
        finally { Interlocked.Add(ref lookupTicks, Stopwatch.GetTimestamp() - start); }
    }

    internal void Put(Request request, IReadOnlySet<string> value)
    {
        if (value.Count > 64 || value.Any(n => n == null || n.Length > 256)) return;
        long cost = request.Key.Bytes + 256 + value.Sum(n => 64L + 2L * n.Length);
        const long budget = 512 * 1024;
        if (cost > budget) return;
        var scope = request.Scope;
        lock (scope)
        {
            if (scope.Mutations != 0 || scope.Epoch != request.Epoch)
            { Interlocked.Increment(ref staleWrites); return; }
            scope.Remove(request.Key);
            if (adaptive && scope.Entries.Count >= scope.Capacity && scope.Capacity < 1024 && scope.Bytes <= budget - cost)
            { scope.Capacity = Math.Min(1024, scope.Capacity * 2); Interlocked.Increment(ref growths); }
            while (scope.Entries.Count >= scope.Capacity || scope.Bytes > budget - cost)
            {
                scope.Remove(scope.Lru.First!.Value); Interlocked.Increment(ref evictions);
            }
            scope.Entries.Add(request.Key, new(value, cost, scope.Lru.AddLast(request.Key)));
            scope.Bytes += cost; Interlocked.Increment(ref stores);
        }
    }
    internal Scope BeginMutation(object context)
    {
        var scope = scopes.GetValue(context, static _ => new Scope());
        lock (scope)
        {
            scope.Mutations++; scope.Epoch++;
            if (scope.Entries.Count != 0) { scope.Clear(); Interlocked.Increment(ref invalidations); }
            return scope;
        }
    }
    internal void EndMutation(Scope scope)
    {
        lock (scope) { scope.Epoch++; scope.Mutations--; }
    }
    internal object Report() => new { hits = Interlocked.Read(ref hits), misses = Interlocked.Read(ref misses),
        stores = Interlocked.Read(ref stores), invalidations = Interlocked.Read(ref invalidations),
        evictions = Interlocked.Read(ref evictions), admissionRefusals = Interlocked.Read(ref admissionRefusals), growths = Interlocked.Read(ref growths), staleWrites = Interlocked.Read(ref staleWrites),
        lookupMs = lookupTicks * 1000d / Stopwatch.Frequency };
}

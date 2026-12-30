using System.Runtime.CompilerServices;
using System.Text;

namespace CinderboxPerformance;

// Memoize only CP's immutable union of dependency names, not token objects or
// provider values. Context identity and mutation epoch are part of every hit.
internal sealed class ScoDependencyCache
{
    internal sealed class Scope
    {
        internal readonly ScoRecent<IReadOnlySet<string>> Entries = new(128, 512 * 1024);
        internal long Epoch;
        internal int Mutations;
    }
    internal sealed record Request(Scope Scope, string Key, long Epoch);
    private readonly ConditionalWeakTable<object, Scope> scopes = new();
    private long hits, misses, stores, invalidations;
    internal bool TryGet(object context, IReadOnlySet<string> names, out IReadOnlySet<string>? value, out Request? request)
    {
        value = null; request = null;
        if (names.Count > 8) return false;
        // Preserve native name casing AND enumeration order. Length framing
        // makes arbitrary names unambiguous, including delimiter characters.
        var key = new StringBuilder();
        foreach (string name in names)
        {
            if (name == null || name.Length > 256) return false;
            key.Append(name.Length).Append(':').Append(name);
        }
        var scope = scopes.GetValue(context, static _ => new Scope());
        lock (scope)
        {
            if (scope.Mutations != 0) return false;
            string k = key.ToString();
            if (scope.Entries.TryGet(k, out value)) { Interlocked.Increment(ref hits); return true; }
            Interlocked.Increment(ref misses);
            request = new(scope, k, scope.Epoch);
            return false;
        }
    }
    internal void Put(Request request, IReadOnlySet<string> value)
    {
        if (value.Count > 64 || value.Any(n => n == null || n.Length > 256)) return;
        lock (request.Scope)
        {
            if (request.Scope.Mutations != 0 || request.Scope.Epoch != request.Epoch) return;
            request.Scope.Entries.Put(request.Key, value, 256 + 2L * request.Key.Length + value.Sum(n => 64L + 2L * n.Length));
            Interlocked.Increment(ref stores);
        }
    }
    internal Scope BeginMutation(object context)
    {
        var scope = scopes.GetValue(context, static _ => new Scope());
        lock (scope)
        {
            scope.Mutations++; scope.Epoch++;
            scope.Entries.Clear();
            Interlocked.Increment(ref invalidations);
            return scope;
        }
    }
    internal void EndMutation(Scope scope)
    {
        lock (scope) { scope.Epoch++; scope.Entries.Clear(); scope.Mutations--; }
    }
    internal object Report() => new { hits = Interlocked.Read(ref hits), misses = Interlocked.Read(ref misses),
        stores = Interlocked.Read(ref stores), invalidations = Interlocked.Read(ref invalidations) };
}

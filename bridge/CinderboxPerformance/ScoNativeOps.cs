using System.Diagnostics;

namespace CinderboxPerformance;

// Ordered immutable path templates. Every caller receives a fresh nonempty
// array, so CP's SplitPatches and migrations cannot modify a cached template.
internal sealed class ScoPathCache
{
    private readonly ScoRecent<string[]> entries = new(2048, 4L * 1024 * 1024);
    private readonly object gate = new();
    private long literals, hits, misses, stores, bypasses;
    internal string[] Get(object lexer, string? raw, string delimiter, bool ignoreEmpty, bool trim,
        Func<object, string?, string, bool, bool, IEnumerable<string>> native, bool qualified)
    {
        if (!qualified || delimiter != "," || !ignoreEmpty || !trim)
        { Interlocked.Increment(ref bypasses); return native(lexer, raw, delimiter, ignoreEmpty, trim).Distinct(StringComparer.OrdinalIgnoreCase).ToArray(); }
        if (raw == null) { Interlocked.Increment(ref literals); return []; }
        if (!raw.Contains(','))
        {
            Interlocked.Increment(ref literals);
            string value = raw.Trim();
            return value.Length == 0 ? [] : [value];
        }
        if (raw.Length > 4096)
        { Interlocked.Increment(ref bypasses); return native(lexer, raw, delimiter, ignoreEmpty, trim).Distinct(StringComparer.OrdinalIgnoreCase).ToArray(); }
        lock (gate)
        {
            if (entries.TryGet(raw, out var saved))
            { hits++; return (string[])saved!.Clone(); }
            misses++;
        }
        // Preserve CP's exact lexical handling when the path contains tokens;
        // otherwise the pinned SplitLexically shortcut is string.Split/Trim.
        string[] result = raw.Contains("{{", StringComparison.Ordinal)
            ? native(lexer, raw, delimiter, ignoreEmpty, trim).Distinct(StringComparer.OrdinalIgnoreCase).ToArray()
            : raw.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
                .Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        if (result.Length <= 256 && result.All(s => s != null))
        {
            lock (gate)
            {
                entries.Put(raw, (string[])result.Clone(), 256 + 2L * raw.Length + result.Sum(s => 64L + 2L * s.Length));
                stores++;
            }
        }
        return result;
    }
    internal object Report()
    { lock (gate) return new { literals, hits, misses, stores, bypasses, cache = entries.Report() }; }
}

internal static class ScoNativeOps
{
    private static long placeholderCalls, literalRaw, hasModChecks;
    internal static string RawTokenName(string? name, bool implied)
    {
        Interlocked.Increment(ref literalRaw);
        return implied ? name ?? "" : "{{" + name + "}}";
    }

    // The native private iterator snapshots the roots then pushes tokens in
    // authored order and pops in reverse order. Child arrays are read only
    // after yielding their parent (which may be changed by the caller).
    internal static object Placeholders<TLex, TToken>(object? source, bool recursive, Func<object, Array?> children)
        where TToken : class
        => Enumerate<TLex, TToken>((IEnumerable<TLex>?)source, recursive, children);

    private static IEnumerable<TToken> Enumerate<TLex, TToken>(IEnumerable<TLex>? source, bool recursive, Func<object, Array?> children)
        where TToken : class
    {
        Interlocked.Increment(ref placeholderCalls);
        TLex[]? roots = source?.ToArray();
        if (roots == null || roots.Length == 0) yield break;
        if (!recursive)
        {
            foreach (var root in roots) if (root is TToken token) yield return token;
            yield break;
        }

        // Avoid allocating a stack for a literal-only or single no-input string.
        TToken? first = null;
        Stack<TToken>? stack = null;
        foreach (var root in roots)
        {
            if (root is not TToken token) continue;
            if (first == null) first = token;
            else
            {
                stack ??= new Stack<TToken>();
                if (stack.Count == 0) stack.Push(first);
                stack.Push(token);
            }
        }
        if (first == null) yield break;
        if (stack == null)
        {
            yield return first;
            Array? parts = children(first);
            if (parts == null || parts.Length == 0) yield break;
            stack = new Stack<TToken>();
            foreach (var part in parts) if (part is TToken token) stack.Push(token);
        }
        while (stack.Count > 0)
        {
            TToken token = stack.Pop();
            yield return token;
            Array? parts = children(token);
            if (parts != null) foreach (var part in parts) if (part is TToken child) stack.Push(child);
        }
    }

    // Native HasMod ApplyContains uses the immutable installed-mod set's
    // comparer and OR semantics. Keep the parsed values exactly as CP made
    // them, including custom separators, duplicates and case.
    internal static bool ContainsInstalled(IReadOnlySet<string> installed, string raw, string[] parsed)
    {
        Interlocked.Increment(ref hasModChecks);
        if (string.IsNullOrWhiteSpace(raw)) return false;
        foreach (string value in parsed) if (installed.Contains(value)) return true;
        return false;
    }

    internal static object Report() => new { placeholderCalls = Interlocked.Read(ref placeholderCalls),
        literalRaw = Interlocked.Read(ref literalRaw), hasModChecks = Interlocked.Read(ref hasModChecks) };
}

// Constant condition results are the actual immutable CP set, obtained from
// native first use. No normalized, configured or token-dependent values enter.
internal sealed class ScoConstantSetCache(int initial = 2048, long budget = 12L * 1024 * 1024, int maxEntries = 32768)
{
    private readonly ScoRecent<IReadOnlySet<string>> entries = new(initial, budget, maxEntries);
    private readonly object gate = new();
    private long hits, misses, stores;
    internal bool TryGet(string key, out IReadOnlySet<string>? value)
    {
        lock (gate)
        {
            if (entries.TryGet(key, out value)) { hits++; return true; }
            misses++; return false;
        }
    }
    internal void Put(string key, IReadOnlySet<string> result)
    {
        if (key.Length > 4096 || result.Count > 256 || result.Any(s => s == null || s.Length > 4096)) return;
        long bytes = 256 + 2L * key.Length + result.Sum(s => 64L + 2L * s.Length);
        lock (gate) { entries.Put(key, result, bytes); stores++; }
    }
    internal object Report() { lock (gate) return new { hits, misses, stores, cache = entries.Report() }; }
}

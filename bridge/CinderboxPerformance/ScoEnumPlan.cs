using System.Collections.Concurrent;

namespace CinderboxPerformance;

// Only positive, exact source text and primitive enum results. Invalid values
// take the native validation path; no context, patch or error object retained.
internal static class ScoEnumPlan
{
    private static long actionHits, actionStores, rateHits, rateStores, nameHits;
    private static class Lane<T> where T : struct, Enum
    {
        internal static readonly ConcurrentDictionary<string, T> Actions = new(StringComparer.Ordinal);
        internal static readonly ConcurrentDictionary<string, T> Rates = new(StringComparer.Ordinal);
        internal static readonly object Gate = new();
        internal static readonly Dictionary<T, string> Names = Enum.GetValues<T>().Distinct().ToDictionary(x => x, x => x.ToString());
        internal static readonly bool Int32 = Enum.GetUnderlyingType(typeof(T)) == typeof(int);
    }
    internal static bool Action<T>(string? source, bool ignoreCase, out T value, bool qualified) where T : struct, Enum
    {
        if (!qualified || !ignoreCase || source == null || source.Length > 128)
            return Enum.TryParse(source, ignoreCase, out value);
        if (Lane<T>.Actions.TryGetValue(source, out value))
        { Interlocked.Increment(ref actionHits); return true; }
        if (!Enum.TryParse(source, true, out value)) return false;
        lock (Lane<T>.Gate)
            if (Lane<T>.Actions.Count < 128 && Lane<T>.Actions.TryAdd(source, value)) Interlocked.Increment(ref actionStores);
        return true;
    }
    internal static bool Rate<T>(string? source, ref T value, ref string? error, bool qualified) where T : struct, Enum
    {
        if (!qualified || source == null || source.Length > 128 || string.IsNullOrWhiteSpace(source) ||
            !Lane<T>.Int32) return false;
        if (Lane<T>.Rates.TryGetValue(source, out T cached))
        { value = cached; error = null; Interlocked.Increment(ref rateHits); return true; }
        if (!Enum.TryParse("OnDayStart", false, out T initial)) return false;
        int bits = Convert.ToInt32(initial);
        foreach (string part in source.Split(','))
        {
            if (!Enum.TryParse(part, true, out T parsed)) return false;
            bits |= Convert.ToInt32(parsed);
        }
        T result = (T)Enum.ToObject(typeof(T), bits);
        lock (Lane<T>.Gate)
            if (Lane<T>.Rates.Count < 128 && Lane<T>.Rates.TryAdd(source, result)) Interlocked.Increment(ref rateStores);
        value = result; error = null; return true;
    }
    // Only declared enum values are interned; unknown values and flags retain
    // native formatting, including aliases and numeric representations.
    internal static string Name<T>(ref T value) where T : struct, Enum
    {
        if (Lane<T>.Names.TryGetValue(value, out string? text))
        { Interlocked.Increment(ref nameHits); return text; }
        return value.ToString();
    }
    internal static object Report() => new { actionHits, actionStores, rateHits, rateStores, nameHits };
}

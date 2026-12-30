namespace CinderboxPerformance;

// Fresh native parts, in authored order. Never cache mutable part instances,
// nested TokenString objects, input arguments or a context across constructions.
internal static class ScoPartPlan
{
    internal static string[] AppendPath(string[] segments, string name)
    {
        var result = new string[segments.Length + 1];
        Array.Copy(segments, result, segments.Length);
        result[^1] = name;
        return result;
    }
    internal static TPart[] Build<TLex, TContext, TPath, TPart>(IEnumerable<TLex> source,
        TContext context, TPath path, Func<TLex, TContext, TPath, TPart> make)
    {
        ArgumentNullException.ThrowIfNull(source);
        if (source is TLex[] array)
        {
            var parts = new TPart[array.Length];
            for (int i = 0; i < array.Length; i++) parts[i] = make(array[i], context, path);
            return parts;
        }
        var result = new List<TPart>();
        foreach (var item in source) result.Add(make(item, context, path));
        return result.ToArray();
    }
}

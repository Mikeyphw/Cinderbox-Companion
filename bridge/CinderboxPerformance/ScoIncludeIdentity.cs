using System.Linq.Expressions;
using System.Globalization;

namespace CinderboxPerformance;

// Qualified against the pinned CP IPatch contract. Capture the actual parent
// even when a child Include is reloaded outside its parent's call stack.
internal sealed class ScoIncludeIdentity
{
    internal sealed record Occurrence(string ParentPath, string IndexPath, string[]? LocalNames);
    private readonly Func<object, object?> parent;
    private readonly Func<object, string?> fromAsset;
    private readonly Func<object, int[]> indexPath;
    private readonly Func<object, IEnumerable<string>?>? localNames;

    private ScoIncludeIdentity(Type patch, Type include)
    {
        parent = Getter<object?>(patch, "ParentPatch", patch);
        fromAsset = Getter<string?>(patch, "FromAsset", typeof(string));
        indexPath = Getter<int[]>(patch, "IndexPath", typeof(int[]));
        // Optional exact shape for native scope names. Never read token values.
        try
        {
            var prop = include.GetProperty("LocalTokensIncludingInherited",
                System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.NonPublic);
            var keys = prop?.PropertyType.GetProperty("Keys");
            if (prop?.GetMethod != null && keys?.GetMethod != null && typeof(IEnumerable<string>).IsAssignableFrom(keys.PropertyType))
            {
                var instance = Expression.Parameter(typeof(object));
                var dictionary = Expression.Variable(prop.PropertyType);
                var read = Expression.Block([dictionary],
                    Expression.Assign(dictionary, Expression.Property(Expression.Convert(instance, include), prop)),
                    Expression.Condition(Expression.Equal(dictionary, Expression.Constant(null, prop.PropertyType)),
                        Expression.Constant(null, typeof(IEnumerable<string>)),
                        Expression.Convert(Expression.Property(dictionary, keys), typeof(IEnumerable<string>))));
                localNames = Expression.Lambda<Func<object, IEnumerable<string>?>>(read, instance).Compile();
            }
        }
        catch { /* parent identity remains usable, scope names unknown */ }
    }
    internal static ScoIncludeIdentity? Create(Type? patch, Type? include)
    {
        try
        {
            if (patch == null || include == null || !patch.IsInterface || !patch.IsAssignableFrom(include)) return null;
            return new(patch, include);
        }
        catch { return null; }
    }
    private static Func<object, T> Getter<T>(Type type, string name, Type expected)
    {
        var prop = type.GetProperty(name);
        if (prop?.PropertyType != expected || prop.GetMethod == null || prop.GetIndexParameters().Length != 0)
            throw new InvalidOperationException("unsupported Include identity");
        var arg = Expression.Parameter(typeof(object));
        return Expression.Lambda<Func<object, T>>(Expression.Convert(
            Expression.Property(Expression.Convert(arg, type), prop), typeof(T)), arg).Compile();
    }
    internal Occurrence? Capture(object patch)
    {
        try
        {
            var indexes = indexPath(patch);
            if (indexes == null || indexes.Length is < 1 or > 64 || indexes.Any(x => x < 0)) return null;
            object? owner = parent(patch);
            string? path = owner == null ? "content.json" : fromAsset(owner);
            if (path == null || !ScoCompiler.IsLiteralRelative(path)) return null;
            string[]? names = null;
            try
            {
                var actual = localNames?.Invoke(patch);
                if (actual != null)
                {
                    names = actual.Take(513).ToArray();
                    if (names.Length > 512) names = null; // opaque on overflow
                }
            }
            catch { }
            return new(path.Replace('\\', '/'), string.Join(".", indexes.Select(i => i.ToString(CultureInfo.InvariantCulture))), names);
        }
        catch { return null; }
    }
}

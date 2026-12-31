using System.Reflection;
using System.Reflection.Emit;
using System.Linq.Expressions;
using System.Runtime.CompilerServices;
using System.Security.Cryptography;
using System.Text;

namespace CinderboxPerformance;

// The kernels do not reference G-Core, Stardew or MonoGame. The runtime binds
// exact methods and data shapes against the loaded assembly.
internal static class GcoIdentity
{
    internal static string? MethodHash(MethodBase method)
    {
        try
        {
            var il = method.GetMethodBody()?.GetILAsByteArray();
            return il is null ? null : Convert.ToHexString(SHA256.HashData(il)).ToLowerInvariant();
        }
        catch { return null; }
    }

    internal static string? Fingerprint(string binding, IEnumerable<MethodBase> methods)
    {
        var records = new List<string>();
        foreach (var method in methods.Distinct())
        {
            string? hash = MethodHash(method);
            if (hash == null) return null;
            records.Add($"{method.Module.ModuleVersionId:D}|{method.MetadataToken:x8}|{method.DeclaringType?.FullName}|{method}|{hash}");
        }
        if (records.Count == 0) return null;
        records.Sort(StringComparer.Ordinal);
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(binding + "\n" + string.Join("\n", records)))).ToLowerInvariant();
    }

    internal static bool Approved(string? actual, string? expected) =>
        actual is { Length: 64 } && expected is { Length: 64 } &&
        string.Equals(actual, expected, StringComparison.OrdinalIgnoreCase);

    internal static bool ExperimentalVersion(string? version) => version is "1.13.0" or "1.14.0";

    internal static string Admission(string? actual, string? expected, string? version, bool experiment)
    {
        if (Approved(actual, expected)) return "reviewed-fingerprint";
        // An explicit reviewed hash is a strict pin. Never silently override
        // a mismatch with the experimental path.
        if (!string.IsNullOrEmpty(expected) || !experiment || !ExperimentalVersion(version) ||
            actual is not { Length: 64 } || !actual.All(Uri.IsHexDigit)) return "refused";
        return "experimental-source-shape";
    }

    internal static bool Empty(MethodInfo method)
    {
        try
        {
            var body = method.GetMethodBody();
            return body?.ExceptionHandlingClauses.Count == 0 &&
                body.GetILAsByteArray() is { } bytes && bytes.Length is > 0 and <= 8 &&
                bytes[^1] == (byte)OpCodes.Ret.Value &&
                bytes.Take(bytes.Length - 1).All(x => x == (byte)OpCodes.Nop.Value);
        }
        catch { return false; }
    }

    // The source's module names are constant string getters. Never cache a
    // dynamic getter, even when the installed mod has the same version.
    internal static bool ConstantName(MethodInfo method, out string name)
    {
        name = "";
        try
        {
            var il = method.GetMethodBody()?.GetILAsByteArray();
            if (il == null || il.Length != 6 || il[0] != OpCodes.Ldstr.Value || il[5] != OpCodes.Ret.Value) return false;
            name = method.Module.ResolveString(BitConverter.ToInt32(il, 1));
            return name.Length <= 256;
        }
        catch { return false; }
    }
}

internal sealed class GcoDispatchPlan<TModule, TEntry, TArg> where TModule : class where TEntry : class
{
    private sealed class Slot
    {
        private TArg argument = default!;
        internal readonly string Label;
        private readonly Action<TArg> invoke;
        internal Slot(Action<TArg> invoke, string label) { this.invoke = invoke; Label = label; callback = Invoke; }
        private Action? callback;
        internal void Run(TEntry entry, TArg value, Action<TEntry, string, Action> guard)
        {
            // Restore the previous argument even if a nested invocation occurs.
            var previous = argument;
            argument = value;
            try { guard(entry, Label, callback!); }
            finally { argument = previous; }
        }
        private void Invoke() => invoke(argument);
    }

    private readonly TModule[] original;
    private readonly TModule[] snapshot;
    private readonly Slot[]? slots;
    private readonly Action<TEntry, string, Action>? guard;
    internal readonly TModule[] Filtered;
    internal readonly MethodInfo[] Dependencies;
    internal bool CanDirect => slots != null && guard != null;
    internal int Skipped => snapshot.Length - Filtered.Length;

    internal GcoDispatchPlan(TModule[] original, MethodInfo baseMethod, MethodInfo baseName, MethodInfo guardMethod,
        string suffix, bool filter, bool direct, Func<MethodBase, bool> foreign)
    {
        this.original = original;
        snapshot = (TModule[])original.Clone();
        var kept = new List<TModule>();
        var slots = new List<Slot>();
        var dependencies = new HashSet<MethodInfo> { baseMethod, guardMethod };
        bool canDirect = direct && !foreign(guardMethod);
        foreach (var module in snapshot)
        {
            if (module == null) throw new InvalidOperationException("null module");
            var actual = module.GetType().GetMethod(baseMethod.Name, BindingFlags.Instance | BindingFlags.Public,
                null, [typeof(TArg)], null) ?? throw new InvalidOperationException("missing override");
            var name = module.GetType().GetMethod(baseName.Name, BindingFlags.Instance | BindingFlags.Public,
                null, Type.EmptyTypes, null) ?? throw new InvalidOperationException("missing module name");
            // Reflection can return a different MethodInfo/ReflectedType for
            // the identical inherited method. Canonicalize by definition.
            bool inheritedBase = actual.Module == baseMethod.Module && actual.MetadataToken == baseMethod.MetadataToken &&
                actual.DeclaringType == baseMethod.DeclaringType;
            if (inheritedBase) actual = baseMethod;
            dependencies.Add(actual);
            dependencies.Add(name);
            if (filter && inheritedBase && GcoIdentity.Empty(actual) && !foreign(actual) &&
                !foreign(name) && !foreign(guardMethod) && GcoIdentity.ConstantName(name, out _))
                continue;
            kept.Add(module);
            if (!canDirect) continue;
            if (foreign(actual) || foreign(name) || !GcoIdentity.ConstantName(name, out string label))
            {
                canDirect = false;
                continue;
            }
            try
            {
                var action = (Action<TArg>)actual.CreateDelegate(typeof(Action<TArg>), module);
                slots.Add(new(action, label + suffix));
            }
            catch { canDirect = false; }
        }
        Filtered = kept.ToArray();
        Dependencies = dependencies.ToArray();
        if (canDirect)
        {
            try
            {
                guard = (Action<TEntry, string, Action>)guardMethod.CreateDelegate(typeof(Action<TEntry, string, Action>));
                this.slots = slots.ToArray();
            }
            catch { /* filtering alone remains possible */ }
        }
    }
    internal bool Matches(TModule[] modules)
    {
        if (!ReferenceEquals(modules, original) || modules.Length != snapshot.Length) return false;
        for (int i = 0; i < modules.Length; i++)
            if (!ReferenceEquals(modules[i], snapshot[i])) return false;
        return true;
    }
    internal void Run(TEntry entry, TArg argument)
    {
        if (!CanDirect) throw new InvalidOperationException("unbound dispatch");
        foreach (var slot in slots!) slot.Run(entry, argument, guard!);
    }
}

// Spatial query preserves list order and is only used to remove entries that
// the native viewport predicate would reject. Native physics and RNG remain
// authoritative. Moving candidates are reindexed after the original update.
internal readonly record struct GcoBounds(float Left, float Top, float Right, float Bottom)
{
    internal bool Valid => float.IsFinite(Left) && float.IsFinite(Top) && float.IsFinite(Right) && float.IsFinite(Bottom)
        && Right >= Left && Bottom >= Top && Left >= -100_000_000 && Top >= -100_000_000
        && Right <= 100_000_000 && Bottom <= 100_000_000;
}

internal sealed class GcoSpatialIndex<T>(Func<T, float> x, Func<T, float> y) where T : class
{
    private const int Cell = 256, MaxItems = 5000, MaxCells = 4096;
    private readonly Dictionary<(int, int), List<int>> buckets = new();
    private readonly List<int> positions = new();
    private readonly List<T> candidates = new();
    private (int, int)[] membership = [];
    private List<T>? source;
    internal int LastCandidates => candidates.Count;
    internal int Count => source?.Count ?? 0;
    private static int Bin(float n)
    {
        if (!float.IsFinite(n) || n < -100_000_000 || n > 100_000_000) throw new ArgumentOutOfRangeException(nameof(n));
        return (int)MathF.Floor(n / Cell);
    }
    private (int, int) Position(T item) => (Bin(x(item)), Bin(y(item)));
    private void Add((int, int) key, int i)
    {
        if (!buckets.TryGetValue(key, out var list)) buckets.Add(key, list = new());
        list.Add(i);
    }
    internal void Clear()
    {
        source = null; buckets.Clear(); positions.Clear(); candidates.Clear(); membership = [];
    }
    private void Build(List<T> list)
    {
        Clear();
        membership = new (int, int)[list.Count];
        for (int i = 0; i < list.Count; i++) Add(membership[i] = Position(list[i]), i);
        source = list;
    }
    internal List<T> Query(List<T> list, GcoBounds bounds)
    {
        if (list.Count > MaxItems || !bounds.Valid) { Clear(); return list; }
        try
        {
            int minX = Bin(bounds.Left), maxX = Bin(bounds.Right), minY = Bin(bounds.Top), maxY = Bin(bounds.Bottom);
            if ((long)(maxX - minX + 1) * (maxY - minY + 1) > MaxCells) { Clear(); return list; }
            if (!ReferenceEquals(source, list) || membership.Length != list.Count) Build(list);
            positions.Clear(); candidates.Clear();
            for (int bx = minX; bx <= maxX; bx++)
                for (int by = minY; by <= maxY; by++)
                    if (buckets.TryGetValue((bx, by), out var indices)) positions.AddRange(indices);
            positions.Sort();
            foreach (int i in positions) candidates.Add(list[i]);
            return candidates;
        }
        catch { Clear(); return list; }
    }
    internal void FinishUpdate()
    {
        if (source == null) return;
        try
        {
            if (source.Count != membership.Length) { Clear(); return; }
            foreach (int i in positions)
            {
                var next = Position(source[i]);
                if (next == membership[i]) continue;
                var old = buckets[membership[i]];
                old.Remove(i);
                if (old.Count == 0) buckets.Remove(membership[i]);
                Add(next, i);
                membership[i] = next;
            }
        }
        catch { Clear(); }
    }
}

internal sealed class GcoOpacityMask
{
    private readonly byte[] bits;
    internal int Length { get; }
    internal int Bytes => bits.Length;
    internal GcoOpacityMask(int count, Func<int, byte> alpha)
    {
        Length = count;
        bits = new byte[checked((count + 7) / 8)];
        for (int i = 0; i < count; i++)
            if (alpha(i) > 220) bits[i >> 3] |= (byte)(1 << (i & 7));
    }
    internal byte Alpha(int index)
    {
        if ((uint)index >= (uint)Length) throw new IndexOutOfRangeException();
        return (bits[index >> 3] & (1 << (index & 7))) != 0 ? (byte)255 : (byte)0;
    }
}

// A distinct zero-length token lives in the native dictionary. Only the
// qualified Solid helper is permitted to dereference it. Weak token keys mean
// native Clear/eviction releases all mask memory without retaining textures.
internal static class GcoRoofPixels<TPixel> where TPixel : struct
{
    internal const int MaxBytes = 2 * 1024 * 1024, MaxEntries = 128;
    private static readonly ConditionalWeakTable<TPixel[], GcoOpacityMask> masks = new();
    private static Func<TPixel, byte>? alpha;
    internal static bool Prepare()
    {
        try
        {
            var pixel = Expression.Parameter(typeof(TPixel), "pixel");
            var member = typeof(TPixel).GetProperty("A");
            if (member?.PropertyType != typeof(byte)) return false;
            alpha ??= Expression.Lambda<Func<TPixel, byte>>(Expression.Property(pixel, member), pixel).Compile();
            return true;
        }
        catch { return false; }
    }
    internal static byte ReadAlpha(TPixel[] pixels, int index)
        => masks.TryGetValue(pixels, out var mask) ? mask.Alpha(index) : alpha!(pixels[index]);

    internal static bool Store<TKey>(Dictionary<TKey, TPixel[]> cache, TKey key, TPixel[] pixels) where TKey : notnull
    {
        if (alpha == null || pixels.Length == 0 || pixels.Length > MaxBytes * 8) return false;
        try
        {
            var mask = new GcoOpacityMask(pixels.Length, i => alpha!(pixels[i]));
            var token = new TPixel[0];
            masks.Add(token, mask);
            cache.Remove(key);
            long bytes = 0;
            foreach (var value in cache.Values)
                bytes += masks.TryGetValue(value, out var found) ? found.Bytes : (long)value.Length * 4;
            while (cache.Count >= MaxEntries || bytes + mask.Bytes > MaxBytes)
            {
                if (cache.Count == 0) return false;
                var first = cache.First();
                bytes -= masks.TryGetValue(first.Value, out var old) ? old.Bytes : (long)first.Value.Length * 4;
                cache.Remove(first.Key);
            }
            cache[key] = token;
            return true;
        }
        catch { return false; }
    }
}

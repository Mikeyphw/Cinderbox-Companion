using System.Collections;
using System.Diagnostics;
using System.Linq.Expressions;
using System.Reflection;
using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// Fused preparation of each actually activated branch of the recursive graph.
// Native Include owners, loading, validation, migrations, patch creation,
// conditions, scopes and invalidation remain authoritative.
internal sealed class ScoFlatIncludeRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP10";
    private readonly ScoFlatIncludePlan cache;
    private readonly IBridge bridge;
    private readonly MethodBase[] guards;
    internal readonly MethodInfo Split, Name;
    internal readonly Type PatchType;
    private bool active = true;
    [ThreadStatic] private static ScoFlatIncludePlan.Tree? tree;
    [ThreadStatic] private static int depth;
    internal void Enter()
    {
        if (depth++ == 0) tree = new();
    }
    internal void Exit(bool success)
    {
        if (depth <= 0) return;
        if (--depth == 0)
        {
            var completed = tree; tree = null;
            if (success && completed != null) cache.CompleteTree(completed);
        }
    }
    private long scopeRefusals;
    private ScoFlatIncludeRuntime(ScoFlatIncludePlan cache, IBridge bridge, MethodBase[] guards,
        MethodInfo split, MethodInfo name, Type patchType)
    { this.cache = cache; this.bridge = bridge; this.guards = guards; Split = split; Name = name; PatchType = patchType; }

    internal static ScoFlatIncludeRuntime? Create(Type loader, Type patch, string directory, string identity)
    {
        try
        {
            if (!RuntimeFeature.IsDynamicCodeCompiled) return null;
            const BindingFlags flags = BindingFlags.NonPublic | BindingFlags.Instance;
            var seq = typeof(IEnumerable<>).MakeGenericType(patch);
            var split = loader.GetMethod("SplitPatches", flags, null, [seq], null)!;
            var name = loader.GetMethod("UniquelyNamePatches", flags, null, [patch.MakeArrayType()], null)!;
            var defaultName = loader.GetMethod("GetDefaultPatchName", flags, null, [patch], null)!;
            var iterator = split.GetCustomAttribute<IteratorStateMachineAttribute>()?.StateMachineType;
            var copy = patch.GetConstructor([patch]);
            var props = new[] { "Action", "Target", "FromFile", "LogName" }.Select(p => patch.GetProperty(p)!).ToArray();
            if (split.ReturnType != seq || name.ReturnType != typeof(void) || defaultName.ReturnType != typeof(string) ||
                iterator == null || copy == null || props.Any(p => p?.PropertyType != typeof(string) || p.GetMethod == null || p.SetMethod == null)) return null;
            var pathUtilities = AppDomain.CurrentDomain.GetAssemblies()
                .Select(a => a.GetType("StardewModdingAPI.Utilities.PathUtilities", false)).SingleOrDefault(t => t != null);
            if (pathUtilities == null) return null;
            MethodBase[] guards = [split, name, defaultName, copy, .. props.SelectMany(p => new[] { p.GetMethod!, p.SetMethod! }),
                .. iterator.GetMethods(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.DeclaredOnly),
                .. loader.GetMethods(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance | BindingFlags.DeclaredOnly)
                    .Where(m => m.Name.StartsWith("<SplitPatches>", StringComparison.Ordinal) || m.Name.StartsWith("<UniquelyNamePatches>", StringComparison.Ordinal)),
                .. pathUtilities.GetMethods(BindingFlags.Public | BindingFlags.Static)
                    .Where(m => m.Name == "NormalizeAssetName"),
                .. loader.GetNestedTypes(BindingFlags.NonPublic).Where(t => t.Name.Contains("DisplayClass", StringComparison.Ordinal) || t.Name == "<>c")
                    .SelectMany(t => t.GetMethods(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance | BindingFlags.DeclaredOnly))
                    .Where(m => m.Name.Contains("UniquelyNamePatches", StringComparison.Ordinal) || m.Name.Contains("SplitPatches", StringComparison.Ordinal))];
            if (guards.Any(m => CpHookOwnership.HasForeign(m, Owner))) return null;
            var cache = new ScoFlatIncludePlan(directory, identity + "|" + pathUtilities.Assembly.ManifestModule.ModuleVersionId + "|" + Environment.Version + "|" + Path.DirectorySeparatorChar);
            var factory = typeof(ScoFlatIncludeRuntime).GetMethod(nameof(CreateBridge), BindingFlags.Static | BindingFlags.NonPublic)!;
            var bridge = (IBridge)factory.MakeGenericMethod(patch).Invoke(null, [cache, split, name, copy, props])!;
            return new(cache, bridge, guards, split, name, patch);
        }
        catch { return null; }
    }

    internal bool Qualify(CpHookOwnership.Snapshot snapshot)
    {
        if (active && !snapshot.AnyForeign(guards, Owner)) return true;
        Interlocked.Increment(ref scopeRefusals); return false;
    }
    internal T[] Prepare<T>(object loader, IEnumerable<T> raw, bool qualified) where T : class =>
        ((Bridge<T>)bridge).Prepare(loader, raw, qualified && active);
    internal void Complete<T>(object loader, T[] rows) where T : class => ((Bridge<T>)bridge).Complete(loader, rows);
    internal object Report() => new { active, scopeRefusals, cache = cache.Report() };
    internal void Stop() { active = false; cache.Stop(); }

    private interface IBridge { }
    private static IBridge CreateBridge<T>(ScoFlatIncludePlan cache, MethodInfo split, MethodInfo name, ConstructorInfo copy, PropertyInfo[] props) where T : class
    {
        var loader = Expression.Parameter(typeof(object));
        var raw = Expression.Parameter(typeof(IEnumerable<T>));
        var rows = Expression.Parameter(typeof(T[]));
        var row = Expression.Parameter(typeof(T));
        var target = Expression.Parameter(typeof(string));
        var file = Expression.Parameter(typeof(string));
        var label = Expression.Parameter(typeof(string));
        var read = Expression.Lambda<Func<T, ScoFlatIncludePlan.Input>>(Expression.New(
            typeof(ScoFlatIncludePlan.Input).GetConstructor([typeof(string), typeof(string), typeof(string), typeof(string)])!,
            props.Select(p => Expression.Property(row, p))), row).Compile();
        var assign = Expression.Lambda<Action<T, string?, string?, string?>>(Expression.Block(
            Expression.Assign(Expression.Property(row, props[1]), target),
            Expression.Assign(Expression.Property(row, props[2]), file),
            Expression.Assign(Expression.Property(row, props[3]), label),
            Expression.Empty()), row, target, file, label).Compile();
        var setName = Expression.Lambda<Action<T, string?>>(Expression.Block(Expression.Assign(Expression.Property(row, props[3]), label),
            Expression.Empty()), row, label).Compile();
        var clone = Expression.Lambda<Func<T, T>>(Expression.New(copy, row), row).Compile();
        var splitNative = Expression.Lambda<Func<object, IEnumerable<T>, IEnumerable<T>>>(Expression.Call(
            Expression.Convert(loader, split.DeclaringType!), split, raw), loader, raw).Compile();
        var nameNative = Expression.Lambda<Action<object, T[]>>(Expression.Call(
            Expression.Convert(loader, name.DeclaringType!), name, rows), loader, rows).Compile();
        return new Bridge<T>(cache, read, assign, setName, clone, splitNative, nameNative);
    }

    private sealed class Tracked<T>(T[] input) : IEnumerable<T>
    {
        internal int Index = -1;
        public IEnumerator<T> GetEnumerator()
        { for (int i = 0; i < input.Length; i++) { Index = i; yield return input[i]; } }
        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    }

    private sealed class Bridge<T>(ScoFlatIncludePlan cache, Func<T, ScoFlatIncludePlan.Input> read,
        Action<T, string?, string?, string?> assign, Action<T, string?> setName, Func<T, T> clone,
        Func<object, IEnumerable<T>, IEnumerable<T>> splitNative, Action<object, T[]> nameNative) : IBridge where T : class
    {
        private sealed record Pending(string Key, ScoFlatIncludePlan.Input[] Input, ScoFlatIncludePlan.Row[] Rows, bool Replay, long Start);
        private readonly ConditionalWeakTable<T[], Pending> pending = new();

        private static bool HasAliasedInputs(T[] inputs)
        {
            if (inputs.Length <= 1) return false;
            if (inputs.Length <= 8)
            {
                for (int i = 1; i < inputs.Length; i++)
                    for (int j = 0; j < i; j++)
                        if (ReferenceEquals(inputs[i], inputs[j])) return true;
                return false;
            }
            return new HashSet<T>(inputs, ReferenceEqualityComparer.Instance).Count != inputs.Length;
        }

        internal T[] Prepare(object loader, IEnumerable<T> raw, bool qualified)
        {
            if (!qualified || raw is not T[] inputs || inputs.Length is < 1 or > ScoFlatIncludePlan.MaxInputs ||
                inputs.Any(x => x == null || x.GetType() != typeof(T)) ||
                HasAliasedInputs(inputs))
                return splitNative(loader, raw).ToArray();
            long start = Stopwatch.GetTimestamp();
            ScoFlatIncludePlan.Input[] fields;
            string? key;
            try { fields = inputs.Select(read).ToArray(); key = cache.Key(fields); }
            catch { return splitNative(loader, raw).ToArray(); }
            if (key == null) return splitNative(loader, raw).ToArray();
            if (tree != null) cache.OpenTree(tree, key);
            if (cache.TryGet(key, fields, out var plan, tree))
            {
                var result = new T[plan!.Rows.Length];
                try
                {
                    // Construct every clone before touching live inputs; a
                    // failed constructor can still fall back to native safely.
                    for (int i = 0; i < result.Length; i++)
                    {
                        var op = plan.Rows[i];
                        result[i] = op.Copy ? clone(inputs[op.Source]) : inputs[op.Source];
                    }
                }
                catch { return splitNative(loader, raw).ToArray(); }
                for (int i = 0; i < result.Length; i++)
                {
                    var op = plan.Rows[i];
                    // Native copy constructor remains authoritative for all
                    // payload fields. For an original unchanged row avoid
                    // three redundant qualified auto-property writes.
                    var input = fields[op.Source];
                    if (op.Copy || input.Target != op.Target || input.File != op.File || input.Name != op.SplitName)
                        assign(result[i], op.Target, op.File, op.SplitName);
                }
                pending.Add(result, new(key, fields, plan.Rows, true, start));
                tree?.Record(key, plan);
                return result;
            }

            // Capture the real native ordered split and source ordinal during a
            // single enumeration. CP's iterator processes one input at a time.
            var track = new Tracked<T>(inputs);
            var list = new List<T>(inputs.Length);
            var tape = new List<ScoFlatIncludePlan.Row>(inputs.Length);
            bool record = true;
            foreach (T item in splitNative(loader, track))
            {
                list.Add(item);
                if (!record) continue;
                if (list.Count > ScoFlatIncludePlan.MaxRows || track.Index < 0 || track.Index >= inputs.Length || item == null || item.GetType() != typeof(T))
                { record = false; tape.Clear(); continue; }
                try
                {
                    var f = read(item);
                    tape.Add(new(track.Index, !ReferenceEquals(item, inputs[track.Index]), f.Target, f.File, f.Name, null));
                }
                catch { record = false; tape.Clear(); }
            }
            var fresh = list.ToArray();
            if (record && fresh.Length != 0) pending.Add(fresh, new(key, fields, tape.ToArray(), false, start));
            return fresh;
        }

        internal void Complete(object loader, T[] rows)
        {
            if (!pending.TryGetValue(rows, out var plan)) { nameNative(loader, rows); return; }
            pending.Remove(rows);
            if (plan.Replay)
            {
                for (int i = 0; i < rows.Length; i++) setName(rows[i], plan.Rows[i].FinalName);
                cache.Replayed(rows.Length, rows.Length, Stopwatch.GetTimestamp() - plan.Start);
                return;
            }
            // Do not suppress native errors or run the naming operation twice.
            nameNative(loader, rows);
            try
            {
                for (int i = 0; i < rows.Length; i++) plan.Rows[i] = plan.Rows[i] with { FinalName = read(rows[i]).Name };
                var compiled = new ScoFlatIncludePlan.Plan(plan.Input, plan.Rows);
                cache.Admit(plan.Key, compiled, Stopwatch.GetTimestamp() - plan.Start);
                if (ScoFlatIncludePlan.Valid(compiled, plan.Input)) tree?.Record(plan.Key, compiled);
            }
            catch { /* diagnostics/cache failures never change successful native results */ }
        }
    }
}

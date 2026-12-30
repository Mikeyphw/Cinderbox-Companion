using System.Linq.Expressions;
using System.Reflection;
using System.Runtime.CompilerServices;
using HarmonyLib;

namespace CinderboxPerformance;

// SCO09: the native scheduler's changed-token and pending indexes remain
// authoritative. Optimize only its synchronous selection, not patch/token
// updates, local links, dependency graph mutation, or asset invalidation.
internal sealed class ScoContextRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO09";
    private readonly Harmony harmony = new(Owner);
    private readonly MethodInfo method;
    private readonly MethodBase[] guards;
    private readonly Func<object, IEnumerable<string>, int, object?> select;
    private static ScoContextRuntime? active;
    private bool enabled = true;
    private long guardTicks, refusals;
    private ScoContextRuntime(MethodInfo method, MethodBase[] guards, Func<object, IEnumerable<string>, int, object?> select)
    { this.method = method; this.guards = guards; this.select = select; }

    internal static ScoContextRuntime? Install(Func<string, Type> need)
    {
        ScoContextRuntime? runtime = null;
        try
        {
            if (active != null || !RuntimeFeature.IsDynamicCodeCompiled) return null;
            var manager = need("ContentPatcher.Framework.PatchManager");
            var patch = need("ContentPatcher.Framework.Patches.IPatch");
            var patchBase = need("ContentPatcher.Framework.Patches.Patch");
            var tokens = need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
            var update = need("ContentPatcher.Framework.Conditions.ContextUpdateType");
            var set = typeof(HashSet<>).MakeGenericType(patch);
            var dictionary = typeof(Dictionary<,>).MakeGenericType(typeof(string), set);
            const BindingFlags flags = BindingFlags.Instance | BindingFlags.NonPublic;
            var target = manager.GetMethod("GetPatchesToUpdate", flags, null, [tokens, update], null)!;
            var affected = manager.GetField("PatchesAffectedByToken", flags)!;
            var pending = manager.GetField("PendingPatches", flags)!;
            var rate = patch.GetProperty("UpdateRate")?.GetMethod!;
            var nativeRate = patchBase.GetProperty("UpdateRate")?.GetMethod!;
            if (target == null || target.ReturnType != set || !dictionary.IsAssignableFrom(affected.FieldType) ||
                pending.FieldType != set || !affected.IsInitOnly || !pending.IsInitOnly ||
                !typeof(IEnumerable<string>).IsAssignableFrom(tokens) || !update.IsEnum || Enum.GetUnderlyingType(update) != typeof(int) ||
                rate == null || nativeRate == null || rate.ReturnType != nativeRate.ReturnType ||
                !rate.ReturnType.IsEnum || Enum.GetUnderlyingType(rate.ReturnType) != typeof(int) ||
                (nativeRate.IsVirtual && !nativeRate.IsFinal)) return null;
            var nativeMap = patchBase.GetInterfaceMap(patch);
            int index = Array.IndexOf(nativeMap.InterfaceMethods, rate);
            if (index < 0 || nativeMap.TargetMethods[index] != nativeRate) return null;
            MethodBase[] guards = [target, rate, nativeRate];
            if (guards.Any(m => CpHookOwnership.HasForeign(m, Owner))) return null;
            var factory = typeof(ScoContextRuntime).GetMethod(nameof(Create), BindingFlags.NonPublic | BindingFlags.Static)!;
            var select = (Func<object, IEnumerable<string>, int, object?>)factory.MakeGenericMethod(patch)
                .Invoke(null, [affected, pending, rate, patchBase])!;
            runtime = new(target, guards, select); active = runtime;
            runtime.harmony.Patch(target, prefix: new HarmonyMethod(typeof(ScoContextRuntime), nameof(Prefix)));
            return runtime;
        }
        catch { runtime?.Stop(); return null; }
    }
    private static Func<object, IEnumerable<string>, int, object?> Create<T>(FieldInfo affected, FieldInfo pending, MethodInfo rate, Type patchBase) where T : class
    {
        var instance = Expression.Parameter(typeof(object));
        var patch = Expression.Parameter(typeof(T));
        var getIndex = Expression.Lambda<Func<object, Dictionary<string, HashSet<T>>>>(
            Expression.Convert(Expression.Field(Expression.Convert(instance, affected.DeclaringType!), affected), typeof(Dictionary<string, HashSet<T>>)), instance).Compile();
        var getPending = Expression.Lambda<Func<object, HashSet<T>>>(
            Expression.Field(Expression.Convert(instance, pending.DeclaringType!), pending), instance).Compile();
        var getRate = Expression.Lambda<Func<T, int>>(Expression.Convert(Expression.Call(patch, rate), typeof(int)), patch).Compile();
        var nativeTypes = patchBase.Assembly.GetTypes().Where(t => !t.IsAbstract && patchBase.IsAssignableFrom(t))
            .Where(t =>
            {
                var map = t.GetInterfaceMap(typeof(T));
                int i = Array.IndexOf(map.InterfaceMethods, rate);
                return i >= 0 && map.TargetMethods[i] == patchBase.GetProperty("UpdateRate")!.GetMethod;
            }).ToHashSet();
        return (self, names, kind) => ScoContextOps.Select(getIndex(self), getPending(self), names, kind, getRate,
            p => nativeTypes.Contains(p.GetType()));
    }
    private static bool Prefix(object __instance, object __0, object __1, ref object __result)
    {
        var r = active;
        if (r?.enabled != true || __0 is not IEnumerable<string> names) return true;
        try
        {
            long start = System.Diagnostics.Stopwatch.GetTimestamp();
            bool conflict = new CpHookOwnership.Snapshot().AnyForeign(r.guards, Owner);
            Interlocked.Add(ref r.guardTicks, System.Diagnostics.Stopwatch.GetTimestamp() - start);
            if (conflict) { Interlocked.Increment(ref r.refusals); return true; }
            object? result = r.select(__instance, names, Convert.ToInt32(__1));
            if (result == null) return true;
            __result = result; return false;
        }
        catch { r.enabled = false; return true; }
    }
    internal object Report() => new { enabled, refusals, guardMs = guardTicks * 1000d / System.Diagnostics.Stopwatch.Frequency, counters = ScoContextOps.Report() };
    internal void Stop()
    {
        enabled = false;
        if (active == this) active = null;
        try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
    }
}

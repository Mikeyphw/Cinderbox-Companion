using System.Linq.Expressions;
using System.Reflection;
using HarmonyLib;

namespace CinderboxPerformance;

// Native Patch and Condition constructors attach arrays of contextual children.
// Compile their array attachment loop, not their mutable state or constructors.
internal sealed class ScoGraphRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO10HF03";
    private readonly Harmony harmony = new(Owner);
    private MethodInfo? target;
    private MethodBase[] guards = [];
    private Action<object, Array>? attach;
    private Type? aggregateType, conditionArray;
    private static ScoGraphRuntime? active;
    private long calls, children;
    internal static ScoGraphRuntime? Install(Func<string, Type> need)
    {
        if (active != null) return null;
        var r = new ScoGraphRuntime();
        try
        {
            var aggregate = need("AggregateContextual");
            var contextual = need("IContextual");
            var condition = need("Conditions.Condition");
            var array = condition.MakeArrayType();
            var enumerable = typeof(IEnumerable<>).MakeGenericType(contextual);
            var add = aggregate.GetMethod("Add", [contextual]);
            r.target = aggregate.GetMethod("Add", [enumerable]);
            if (add?.ReturnType != aggregate || r.target?.ReturnType != aggregate || !enumerable.IsAssignableFrom(array)) return null;
            r.guards = [add, r.target];
            if (new CpHookOwnership.Snapshot().AnyForeign(r.guards, Owner)) return null;
            // Exact native Condition[] only; don't optimize lazy or custom enumerables.
            var self = Expression.Parameter(typeof(object));
            var items = Expression.Parameter(typeof(Array));
            var typed = Expression.Variable(array);
            var i = Expression.Variable(typeof(int));
            var end = Expression.Label();
            var loop = Expression.Loop(Expression.IfThenElse(
                Expression.LessThan(i, Expression.ArrayLength(typed)),
                Expression.Block(Expression.Call(Expression.Convert(self, aggregate), add,
                    Expression.Convert(Expression.ArrayIndex(typed, i), contextual)), Expression.PostIncrementAssign(i), Expression.Empty()),
                Expression.Break(end)), end);
            r.attach = Expression.Lambda<Action<object, Array>>(Expression.Block([typed, i],
                Expression.Assign(typed, Expression.Convert(items, array)), Expression.Assign(i, Expression.Constant(0)), loop), self, items).Compile();
            r.aggregateType = aggregate; r.conditionArray = array;
            active = r;
            r.harmony.Patch(r.target, prefix: new HarmonyMethod(typeof(ScoGraphRuntime), nameof(Prefix)));
            return r;
        }
        catch { r.Stop(); return null; }
    }
    internal bool Qualify(CpHookOwnership.Snapshot snapshot) => !snapshot.AnyForeign(guards, Owner);
    private static bool Prefix(object __instance, object? __0, ref object __result)
    {
        var r = active;
        if (r == null || !CpIncludeRuntime.GraphConstructionScope || __instance.GetType() != r.aggregateType ||
            __0?.GetType() != r.conditionArray || __0 is not Array values) return true;
        // Native single-child Add still handles duplicate identity, mutation,
        // readiness, null entries and exceptions in authored order.
        r.attach!(__instance, values);
        r.calls++; r.children += values.Length;
        __result = __instance; return false;
    }
    internal object Report() => new { calls, children };
    internal void Stop()
    {
        if (active == this) active = null;
        if (target != null) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

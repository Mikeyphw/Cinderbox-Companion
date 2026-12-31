using System.Linq.Expressions;
using System.Reflection;
using HarmonyLib;

namespace CinderboxPerformance;

// CP 2.9.1 ManualValueProvider.GetValues validates the empty input and
// returns its current immutable Values snapshot. Token.GetValues wraps that
// snapshot in an immutable set. Replay only the native result of this exact
// no-argument lane, keyed by the live snapshot, never by token name or tick.
internal sealed class ScoValueRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO11HF03";
    private readonly Harmony harmony = new(Owner);
    private readonly List<MethodBase> targets = [];
    private MethodBase[] guards = [];
    private Func<object, object?>? provider, snapshot;
    private Type? tokenType, providerType, immutable;
    private object? empty;
    private static ScoValueRuntime? active;
    [ThreadStatic] private static ScoValueMemo? scope;
    private long hits, stores, conditionHits, conditionStores, singleConditionFast, refused;
    internal static ScoValueRuntime? Install(Assembly cp, MethodInfo update, MethodInfo patchUpdate)
    {
        if (active != null) return null;
        var r = new ScoValueRuntime();
        try
        {
            Type Need(string name) => cp.GetType("ContentPatcher.Framework." + name, true)!;
            var token = Need("Tokens.Token");
            var manual = Need("Tokens.ValueProviders.ManualValueProvider");
            var provider = Need("Tokens.ValueProviders.IValueProvider");
            var baseProvider = Need("Tokens.ValueProviders.BaseValueProvider");
            var input = Need("Tokens.IInputArguments");
            var empty = Need("Tokens.InputArguments").GetProperty("Empty", BindingFlags.Static | BindingFlags.Public);
            var set = cp.GetType("Pathoschild.Stardew.Common.Utilities.IInvariantSet", true)!;
            r.immutable = cp.GetType("Pathoschild.Stardew.Common.Utilities.InvariantSet", true)!;
            const BindingFlags instance = BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public;
            var get = token.GetMethod("GetValues", [input]);
            var backing = manual.GetField("Values", instance);
            var getProvider = token.GetProperty("Values", instance)?.GetMethod;
            var native = manual.GetMethod("GetValues", [input]);
            var assert = baseProvider.GetMethod("AssertInput", instance, null, [input], null);
            var validate = baseProvider.GetMethod("TryValidateInput", [input, typeof(string).MakeByRefType()]);
            if (get?.ReturnType != set || backing?.FieldType != set || getProvider?.ReturnType != provider ||
                native?.ReturnType != typeof(IEnumerable<string>) || assert?.ReturnType != typeof(void) ||
                validate?.ReturnType != typeof(bool) || empty?.PropertyType != input ||
                !typeof(IReadOnlySet<string>).IsAssignableFrom(set)) return null;
            var setMethods = r.immutable.GetMethods(instance | BindingFlags.DeclaredOnly);
            var conditionGetter = Need("Conditions.Condition").GetProperty("CurrentValues")?.GetMethod;
            var emptyMethods = Need("Tokens.EmptyInputArguments").GetMethods(instance | BindingFlags.DeclaredOnly);
            if (conditionGetter?.ReturnType != set) return null;
            r.guards = [get, getProvider, native, assert, validate, empty.GetMethod!, conditionGetter, .. setMethods, .. emptyMethods];
            if (new CpHookOwnership.Snapshot().AnyForeign(r.guards, Owner)) return null;
            var obj = Expression.Parameter(typeof(object));
            r.provider = Expression.Lambda<Func<object, object?>>(Expression.Convert(
                Expression.Call(Expression.Convert(obj, token), getProvider), typeof(object)), obj).Compile();
            r.snapshot = Expression.Lambda<Func<object, object?>>(Expression.Convert(
                Expression.Field(Expression.Convert(obj, manual), backing), typeof(object)), obj).Compile();
            r.empty = empty.GetValue(null); r.tokenType = token; r.providerType = manual;
            if (r.empty == null) return null;
            active = r;
            CpEvaluationOps.ConditionMemoEligible = actual => scope != null && actual?.GetType() == r.immutable;
            CpEvaluationOps.ConditionMemoGet = TryCondition;
            CpEvaluationOps.ConditionMemoPut = PutCondition;
            r.targets.Add(get);
            r.harmony.Patch(get, prefix: Hook(nameof(Prefix)), postfix: Hook(nameof(Postfix)));
            foreach (var method in new[] { update, patchUpdate })
            {
                r.targets.Add(method);
                r.harmony.Patch(method, prefix: Hook(nameof(ScopePrefix)), finalizer: Hook(nameof(ScopeFinalizer)));
            }
            return r;
        }
        catch { r.Stop(); return null; }
    }
    private static HarmonyMethod Hook(string name) => new(typeof(ScoValueRuntime), name);
    private static void ScopePrefix(out ScoValueMemo? __state)
    {
        __state = scope; scope = null;
        if (active is not { } r) return;
        if (new CpHookOwnership.Snapshot().AnyForeign(r.guards, Owner)) { r.refused++; return; }
        scope = __state ?? new(); // nested qualified updates share immutable provider/snapshot keys
    }
    private static Exception? ScopeFinalizer(Exception? __exception, ScoValueMemo? __state)
    { scope = __state; return __exception; }
    private static bool Prefix(object __instance, object __0, ref object __result, out object? __state)
    {
        __state = null;
        var r = active; var cache = scope;
        if (r == null || cache == null || !ReferenceEquals(__0, r.empty) || __instance.GetType() != r.tokenType) return true;
        var provider = r.provider!(__instance);
        if (provider?.GetType() != r.providerType) return true;
        var version = r.snapshot!(provider);
        if (version?.GetType() != r.immutable) return true;
        // Key by provider too: native input validation is specific to the provider.
        // ManualValueProvider has the same validation rules for every instance,
        // but admission remains per token/snapshot to avoid assumptions.
        if (cache.TryGet(provider, version, out var value)) { __result = value!; r.hits++; return false; }
        __state = version; return true;
    }
    private static void Postfix(object __instance, object __result, object? __state)
    {
        var r = active; var cache = scope;
        if (r == null || cache == null || __state == null || __result?.GetType() != r.immutable ||
            !ReferenceEquals(r.snapshot!(r.provider!(__instance)!), __state)) return;
        cache.Put(r.provider!(__instance)!, __state, __result); r.stores++;
    }
    internal static bool TryCondition(object actual, object expected, out bool match)
    {
        match = false;
        var r = active;
        if (r == null || scope == null || actual?.GetType() != r.immutable || expected?.GetType() != r.immutable) return false;
        if (actual is IReadOnlySet<string> actualSet && expected is IReadOnlySet<string> expectedSet)
        {
            // Native sets use the same comparer. For a one-value condition
            // a direct lookup avoids enumerating every dynamic choice.
            if (expectedSet.Count == 0) { r.singleConditionFast++; return true; }
            if (expectedSet.Count == 1 && actualSet.Count >= 4)
            {
                foreach (string wanted in expectedSet) { match = actualSet.Contains(wanted); break; }
                r.singleConditionFast++; return true;
            }
        }
        if (!scope.TryCondition(actual, expected, out match)) return false;
        r.conditionHits++; return true;
    }
    internal static void PutCondition(object actual, object expected, bool match)
    {
        var r = active;
        if (r == null || scope == null || actual?.GetType() != r.immutable || expected?.GetType() != r.immutable) return;
        scope.PutCondition(actual, expected, match); r.conditionStores++;
    }
    internal object Report() => new { hits, stores, conditionHits, conditionStores, singleConditionFast, refused };
    internal void Stop()
    {
        if (active == this) { active = null; CpEvaluationOps.ConditionMemoEligible = null; CpEvaluationOps.ConditionMemoGet = null; CpEvaluationOps.ConditionMemoPut = null; }
        scope = null;
        foreach (var target in targets) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

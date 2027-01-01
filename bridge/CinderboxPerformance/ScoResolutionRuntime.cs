using System.Linq.Expressions;
using System.Reflection;
using System.Runtime.CompilerServices;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

internal sealed class ScoResolutionRuntime
{
    internal const string Owner = "Mikeyphw.CinderboxPerformance.SCO11HF02";
    private readonly Harmony harmony = new(Owner);
    private static ScoResolutionRuntime? active;
    [ThreadStatic] private static ScoResolutionMemo? scope;
    [ThreadStatic] private static int mutationDepth;
    private MethodInfo? lookup, contexts;
    private MethodBase[] guards = [];
    private readonly List<MethodBase> targets = [];
    private Func<object, string, bool, object?>? resolve;
    private Func<object, object>? parent;
    private Type? nativeParent, nativeContext;
    private ScoValueRuntime? valueRuntime;
    private long epoch, hits, nativeReads, scopes, rejectedScopes;

    internal static ScoResolutionRuntime? Install(IModHelper helper, bool enabled)
    {
        if (CpNativeOwnership.HasNativeFork()) { return null; }
        if (!enabled || active != null || !RuntimeFeature.IsDynamicCodeCompiled) return null;
        var r = new ScoResolutionRuntime();
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (cp?.ManifestModule.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1") ||
                helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1") return null;
            Type Need(string name) => cp.GetType(name, true)!;
            var mod = Need("ContentPatcher.Framework.ModTokenContext");
            var generic = Need("ContentPatcher.Framework.GenericTokenContext");
            var manager = Need("ContentPatcher.Framework.TokenManager");
            var iface = Need("ContentPatcher.Framework.Tokens.IContext");
            var token = Need("ContentPatcher.Framework.Tokens.IToken");
            var patchManager = Need("ContentPatcher.Framework.PatchManager");
            var set = Need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
            const BindingFlags fields = BindingFlags.NonPublic | BindingFlags.Instance;
            var lookup = mod.GetMethod("GetToken", [typeof(string), typeof(bool)]);
            var aliases = mod.GetMethod("ResolveAlias", [typeof(string)]);
            var contexts = mod.GetMethod("GetContexts", fields);
            var p = mod.GetField("ParentContext", fields);
            var local = mod.GetField("LocalContext", fields);
            var dynamic = mod.GetField("DynamicContext", fields);
            var get = iface.GetMethod("GetToken", [typeof(string), typeof(bool)]);
            var global = manager.GetMethod("GetToken", [typeof(string), typeof(bool)]);
            var genericGet = generic.GetMethod("GetToken", [typeof(string), typeof(bool)]);
            if (lookup?.ReturnType != token || aliases?.ReturnType != typeof(string) ||
                contexts?.ReturnType != typeof(IEnumerable<>).MakeGenericType(iface) ||
                p?.FieldType != iface || local?.FieldType != generic || dynamic?.FieldType != generic ||
                !p.IsInitOnly || !local.IsInitOnly || !dynamic.IsInitOnly ||
                get?.ReturnType != token || global?.ReturnType != token || genericGet?.ReturnType != token) return null;
            var mutations = new MethodInfo?[] {
                generic.GetMethod("Save", [token]), generic.GetMethod("Remove", [typeof(string)]),
                mod.GetMethod("AddAliasTokenName", [typeof(string), typeof(string)])
            };
            if (mutations.Any(m => m?.ReturnType != typeof(void))) return null;
            var globalField = manager.GetField("GlobalContext", fields);
            if (globalField?.FieldType != generic || !globalField.IsInitOnly) return null;
            var update = manager.GetMethod("UpdateContext", [set.MakeByRefType()]);
            var patchUpdate = patchManager.GetMethod("UpdateContext", [typeof(IGameContentHelper), set,
                Need("ContentPatcher.Framework.Conditions.ContextUpdateType")]);
            if (update?.ReturnType != typeof(void) || patchUpdate?.ReturnType != typeof(void)) return null;
            r.guards = [lookup, aliases, contexts, get, global, genericGet, .. mutations.Select(m => m!)];
            if (r.guards.Any(m => CpHookOwnership.HasForeign(m, Owner))) return null;
            var self = Expression.Parameter(typeof(object)); var name = Expression.Parameter(typeof(string));
            var enforce = Expression.Parameter(typeof(bool)); var typed = Expression.Convert(self, mod);
            var alias = Expression.Variable(typeof(string));
            Expression Call(FieldInfo f) => Expression.Call(Expression.Field(typed, f), get, alias, enforce);
            // Native priority and short circuit are retained, with no
            // intermediate array or iterator and no provider-value caching.
            r.resolve = Expression.Lambda<Func<object, string, bool, object?>>(Expression.Block([alias],
                Expression.Assign(alias, Expression.Call(typed, aliases, name)),
                Expression.Convert(Expression.Coalesce(Call(p), Expression.Coalesce(Call(local), Call(dynamic))), typeof(object))),
                self, name, enforce).Compile();
            r.parent = Expression.Lambda<Func<object, object>>(Expression.Convert(Expression.Field(typed, p), typeof(object)), self).Compile();
            r.lookup = lookup; r.contexts = contexts; r.nativeParent = manager; r.nativeContext = mod; active = r;
            r.Patch(lookup, nameof(LookupPrefix));
            foreach (var mutation in mutations)
            {
                r.targets.Add(mutation!);
                r.harmony.Patch(mutation!, prefix: Hook(nameof(MutationPrefix)), finalizer: Hook(nameof(MutationFinalizer)));
            }
            foreach (var target in new[] { update, patchUpdate })
            {
                r.targets.Add(target);
                r.harmony.Patch(target, prefix: Hook(nameof(ScopePrefix)), finalizer: Hook(nameof(ScopeFinalizer)));
            }
            r.valueRuntime = ScoValueRuntime.Install(cp, update, patchUpdate);
            return r;
        }
        catch { r.Stop(); return null; }
    }

    // The other mod's private GetContexts optimization is optional. Only
    // cede it while our exact traversal and mutation guards are admitted.
    internal static bool OwnsConstructor(MethodBase target) =>
        active is { } r && target is ConstructorInfo && target.DeclaringType == r.nativeContext &&
        r.contexts != null && OwnsTraversal(r.contexts);

    internal static bool OwnsTraversal(MethodBase target) =>
        active is { } r && r.contexts == target && r.lookup != null &&
        !r.guards.Any(m => CpHookOwnership.HasForeign(m, Owner));

    private static HarmonyMethod Hook(string name) => new(typeof(ScoResolutionRuntime), name);
    private void Patch(MethodBase method, string prefix)
    { targets.Add(method); harmony.Patch(method, prefix: Hook(prefix)); }

    private static void ScopePrefix(out ScoResolutionMemo? __state)
    {
        __state = scope; scope = null;
        var r = active; if (r == null) return;
        try
        {
            if (r.guards.Any(m => CpHookOwnership.HasForeign(m, Owner)))
            { Interlocked.Increment(ref r.rejectedScopes); return; }
            scope = __state ?? new(); Interlocked.Increment(ref r.scopes);
        }
        catch { scope = null; }
    }
    private static Exception? ScopeFinalizer(Exception? __exception, ScoResolutionMemo? __state)
    { scope = __state; return __exception; }
    private static void MutationPrefix()
    { mutationDepth++; if (active is { } r) Interlocked.Increment(ref r.epoch); }
    private static Exception? MutationFinalizer(Exception? __exception)
    { if (mutationDepth > 0) mutationDepth--; if (active is { } r) Interlocked.Increment(ref r.epoch); return __exception; }

    private static bool LookupPrefix(object __instance, string __0, bool __1, ref object? __result)
    {
        var r = active; var cache = scope;
        if (r == null || cache == null || mutationDepth != 0 || __0 == null || __instance.GetType() != r.nativeContext ||
            r.parent!(__instance)?.GetType() != r.nativeParent) return true;
        long before = Interlocked.Read(ref r.epoch);
        if (!__1 && cache.TryGet(__instance, __0, before, out var hit) && before == Interlocked.Read(ref r.epoch))
        { __result = hit; Interlocked.Increment(ref r.hits); return false; }
        // Readiness-sensitive resolution is always live, and missing tokens
        // are never memoized. Native exceptions propagate without a retry.
        var found = r.resolve!(__instance, __0, __1);
        Interlocked.Increment(ref r.nativeReads);
        if (!__1 && found != null && before == Interlocked.Read(ref r.epoch))
            cache.Put(__instance, __0, found, before);
        __result = found;
        return false;
    }

    internal object Report() => new { hits, nativeReads, scopes, rejectedScopes, epoch, dynamicMemo = valueRuntime?.Report() };
    internal void Stop()
    {
        valueRuntime?.Stop();
        if (active == this) active = null;
        scope = null;
        foreach (var target in targets) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

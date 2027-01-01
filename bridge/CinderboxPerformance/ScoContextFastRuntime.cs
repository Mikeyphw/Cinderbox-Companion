using System.Collections;
using System.Linq.Expressions;
using System.Reflection;
using HarmonyLib;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// Exact CP build only. Skip a no-work context using LIVE native tables;
// never memoize a mutable token or skip a dependent dynamic token update.
internal sealed class ScoContextFastRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO11HF04";
    private static ScoContextFastRuntime? active;
    private readonly Harmony harmony = new(Owner);
    private readonly List<MethodBase> targets = [];
    private MethodInfo? contextUpdate, assetRequest;
    private Func<object, bool>? hasNew;
    private Func<object, object?>? local, tokens, dynamicTokens, dependents, provider, targetIndex;
    private Func<object, int>? pendingCount;
    private Type? tokenType, immutableProvider;
    private MethodBase[] contextGuards = [], assetGuards = [];
    private long contextSkips, contextNative, assetSkips, assetNative;
    private const BindingFlags Instance = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;

    internal static ScoContextFastRuntime? Install(bool enabled)
    {
        if (CpNativeOwnership.HasNativeFork()) { return null; }
        if (!enabled || active != null) return null;
        var r = new ScoContextFastRuntime();
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (cp?.ManifestModule.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1")) return null;
            active = r;
            r.AddContext(cp);
            r.AddAsset(cp);
            return r;
        }
        catch { r.Stop(); return null; }
    }

    private static Func<object, T> Read<T>(MemberInfo member)
    {
        var instance = Expression.Parameter(typeof(object));
        return Expression.Lambda<Func<object, T>>(Expression.Convert(
            Expression.MakeMemberAccess(Expression.Convert(instance, member.DeclaringType!), member), typeof(T)), instance).Compile();
    }

    private void AddContext(Assembly cp)
    {
        try
        {
            Type Need(string name) => cp.GetType("ContentPatcher.Framework." + name, true)!;
            var context = Need("ModTokenContext");
            var generic = Need("GenericTokenContext");
            var set = cp.GetType("Pathoschild.Stardew.Common.Utilities.IInvariantSet", true)!;
            tokenType = Need("Tokens.Token");
            immutableProvider = Need("Tokens.ValueProviders.ImmutableValueProvider");
            var update = context.GetMethod("UpdateContext", [set]);
            var newField = context.GetField("HasNewTokens", Instance);
            var localField = context.GetField("LocalContext", Instance);
            var tokenField = generic.GetField("Tokens", Instance);
            var dynamicField = context.GetField("DynamicTokens", Instance);
            var deps = context.GetProperty("DynamicTokenDependents", Instance);
            var value = tokenType.GetProperty("Values", Instance);
            if (update?.ReturnType != typeof(void) || newField?.FieldType != typeof(bool) ||
                localField?.FieldType != generic || tokenField == null || dynamicField == null ||
                deps?.GetMethod == null || value?.GetMethod == null ||
                !typeof(IDictionary).IsAssignableFrom(tokenField.FieldType) ||
                !typeof(IDictionary).IsAssignableFrom(dynamicField.FieldType) ||
                !typeof(IDictionary).IsAssignableFrom(deps.PropertyType)) return;
            contextGuards = [update, deps.GetMethod, value.GetMethod,
                .. immutableProvider.GetMethods(Instance).Where(m => m.Name == "UpdateContext"),
                .. tokenType.GetMethods(Instance).Where(m => m.Name == "UpdateContext")];
            if (new CpHookOwnership.Snapshot().AnyForeign(contextGuards, Owner)) return;
            hasNew = Read<bool>(newField); local = Read<object?>(localField); tokens = Read<object?>(tokenField);
            dynamicTokens = Read<object?>(dynamicField); dependents = Read<object?>(deps); provider = Read<object?>(value);
            harmony.Patch(update, prefix: new HarmonyMethod(typeof(ScoContextFastRuntime), nameof(ContextPrefix)));
            targets.Add(update); contextUpdate = update;
        }
        catch { }
    }

    private static bool ContextPrefix(object __instance, object __0)
    {
        var r = active;
        if (r == null) return true;
        try
        {
            if (r.hasNew!(__instance) || r.local!(__instance) is not { } lc ||
                r.tokens!(lc) is not IDictionary locals ||
                r.dynamicTokens!(__instance) is not IDictionary dynamic ||
                r.dependents!(__instance) is not IDictionary deps || __0 is not IEnumerable<string> changed)
                return r.ContextFallback();
            // An exact native immutable provider has no per-tick state to update.
            // Third-party providers and all mutable local tokens stay native.
            foreach (object? token in locals.Values)
                if (token?.GetType() != r.tokenType || r.provider!(token)?.GetType() != r.immutableProvider)
                    return r.ContextFallback();
            if (dynamic.Count != 0)
                foreach (string name in changed)
                    if (deps.Contains(name)) return r.ContextFallback();
            if (new CpHookOwnership.Snapshot().AnyForeign(r.contextGuards, Owner)) return r.ContextFallback();
            Interlocked.Increment(ref r.contextSkips); return false;
        }
        catch { return r.ContextFallback(); }
    }
    private bool ContextFallback() { Interlocked.Increment(ref contextNative); return true; }

    private void AddAsset(Assembly cp)
    {
        try
        {
            var manager = cp.GetType("ContentPatcher.Framework.PatchManager", true)!;
            var request = manager.GetMethod("OnAssetRequested", [typeof(AssetRequestedEventArgs), typeof(bool)]);
            var index = manager.GetField("PatchesByCurrentTarget", Instance);
            var wait = manager.GetField("PendingPatches", Instance);
            if (request?.ReturnType != typeof(void) || index == null || wait == null ||
                !typeof(IDictionary).IsAssignableFrom(index.FieldType)) return;
            // Only an absent key can skip. Any registered patch, even an
            // empty or disabled bucket, is handled by native loader/editor logic.
            assetGuards = [request, .. manager.GetMethods(Instance).Where(m => m.Name is "GetCurrentEditors" or "GetCurrentLoaders")];
            if (CpHookOwnership.HasForeign(request, Owner)) return;
            var count = wait.FieldType.GetProperty("Count");
            if (count?.PropertyType != typeof(int) || count.GetMethod == null) return;
            var self = Expression.Parameter(typeof(object));
            pendingCount = Expression.Lambda<Func<object, int>>(Expression.Property(
                Expression.Field(Expression.Convert(self, manager), wait), count), self).Compile();
            targetIndex = Read<object?>(index);
            harmony.Patch(request, prefix: new HarmonyMethod(typeof(ScoContextFastRuntime), nameof(AssetPrefix)));
            targets.Add(request); assetRequest = request;
        }
        catch { }
    }

    private static bool AssetPrefix(object __instance, AssetRequestedEventArgs __0)
    {
        var r = active;
        if (r == null) return true;
        try
        {
            // Do not bypass pending Include work; require the native set to
            // expose a count via ICollection or the exact HashSet Count getter.
            if (r.pendingCount!(__instance) != 0 ||
                r.targetIndex!(__instance) is not IDictionary index || index.Contains(__0.NameWithoutLocale) ||
                r.assetGuards.Any(m => !CpEvaluation.Owns(m, "loader-filter") && CpHookOwnership.HasForeign(m, Owner)))
            { Interlocked.Increment(ref r.assetNative); return true; }
            Interlocked.Increment(ref r.assetSkips); return false;
        }
        catch { Interlocked.Increment(ref r.assetNative); return true; }
    }

    internal static bool Owns(MethodBase target) => active is { } r &&
        (target == r.contextUpdate || target == r.assetRequest) && !CpHookOwnership.HasForeign(target, Owner);
    internal object Report() => new { contextInstalled = contextUpdate != null, assetInstalled = assetRequest != null,
        contextSkips, contextNative, assetSkips, assetNative };
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

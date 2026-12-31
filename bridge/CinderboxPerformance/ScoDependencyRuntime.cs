using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

// CP 2.9.1 PatchManager.ResolveTokensUsed calls only ResolveAlias,
// GetTokensWhichAffect and immutable set operations. Those tables change in
// the guarded mutators below; no provider values or readiness are read.
internal sealed class ScoDependencyRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO06";
    private readonly Harmony harmony = new(Owner);
    private readonly ScoDependencyCache cache = new(adaptive: true);
    private readonly ScoWorkEconomics economics = new(32);
    private readonly Type immutableType;
    private readonly MethodInfo target;
    private readonly MethodInfo[] guards, mutations;
    private static ScoDependencyRuntime? active;
    private bool enabled;
    private long nativeTicks, nativeCalls, guardTicks;
    private ScoDependencyRuntime(Type immutableType, MethodInfo target, MethodInfo[] guards, MethodInfo[] mutations)
    { this.immutableType = immutableType; this.target = target; this.guards = guards; this.mutations = mutations; }

    internal static ScoDependencyRuntime? Install(IModHelper helper, out string reason)
    {
        reason = "unqualified dependency adapter";
        ScoDependencyRuntime? r = null;
        try
        {
            if (active != null || helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1") return null;
            var cp = AppDomain.CurrentDomain.GetAssemblies().Single(a => a.GetName().Name == "ContentPatcher");
            if (cp.ManifestModule.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1") ||
                cp.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4") return null;
            Type Need(string n) => cp.GetType(n, true)!;
            var context = Need("ContentPatcher.Framework.ModTokenContext");
            var manager = Need("ContentPatcher.Framework.PatchManager");
            var set = Need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
            var immutable = Need("Pathoschild.Stardew.Common.Utilities.InvariantSet");
            var target = manager.GetMethod("ResolveTokensUsed", BindingFlags.NonPublic | BindingFlags.Instance, null, [set, context], null)!;
            var mutations = new[] { "AddDynamicToken", "AddAliasTokenName", "AddLocalToken", "RemoveLocalToken" }
                .Select(n => context.GetMethods(BindingFlags.Public | BindingFlags.Instance).Single(m => m.Name == n)).ToArray();
            var alias = context.GetMethod("ResolveAlias", [typeof(string)])!;
            var dependencies = context.GetMethod("GetTokensWhichAffect", [typeof(string)])!;
            if (target == null || target.ReturnType != set || !typeof(IReadOnlySet<string>).IsAssignableFrom(set) ||
                !set.IsAssignableFrom(immutable) || alias.ReturnType != typeof(string) || dependencies.ReturnType != set ||
                mutations.Any(m => m.IsStatic || m.IsGenericMethod)) return null;
            var guards = mutations.Append(target).Append(alias).Append(dependencies).ToArray();
            if (guards.Any(Foreign)) { reason = "foreign dependency owner: " + string.Join("; ", guards.Where(Foreign).Select(m => m.Name + "=" + CpHookOwnership.Summary([m], Owner))); return null; }
            // Only AddDynamicToken and AddAliasTokenName write the two tables
            // consulted by ResolveTokensUsed. Local token add/remove remain
            // ownership guards but do not needlessly invalidate dependency unions.
            var writers = mutations.Where(m => m.Name is "AddDynamicToken" or "AddAliasTokenName").ToArray();
            r = new(immutable, target, guards, writers); active = r;
            foreach (var m in writers)
                r.harmony.Patch(m, prefix: Hook(nameof(MutationPrefix)), finalizer: Hook(nameof(MutationFinalizer)));
            r.harmony.Patch(target, prefix: Hook(nameof(Prefix)), postfix: Hook(nameof(Postfix)));
            r.enabled = true; reason = "installed; immutable scoped dependency unions"; return r;
        }
        catch (Exception ex) { r?.Stop(); reason = "dependency adapter refused: " + ex.GetType().Name; return null; }
    }
    private static HarmonyMethod Hook(string name) => new(typeof(ScoDependencyRuntime), name);
    private static bool Foreign(MethodBase m) => CpHookOwnership.HasForeign(m, Owner);
    private static void MutationPrefix(object __instance, out ScoDependencyCache.Scope? __state)
    {
        __state = null;
        var r = active;
        if (r?.enabled != true) return;
        try { __state = r.cache.BeginMutation(__instance); }
        catch { r.enabled = false; }
    }
    private static Exception? MutationFinalizer(Exception? __exception, ScoDependencyCache.Scope? __state)
    {
        if (__state != null)
            try { active?.cache.EndMutation(__state); } catch { if (active != null) active.enabled = false; }
        return __exception;
    }
    private readonly record struct Measurement(ScoDependencyCache.Request? Request, long Start, bool Sample);
    private static bool Prefix(object __0, object __1, ref object __result, out Measurement? __state)
    {
        __state = null;
        var r = active;
        if (r?.enabled != true || __0 is not IReadOnlySet<string> names || __0.GetType() != r.immutableType) return true;
        try
        {
            if (!r.economics.ShouldAttempt)
            {
                if (r.economics.ShouldSample) __state = new Measurement(null, System.Diagnostics.Stopwatch.GetTimestamp(), true);
                else r.economics.Bypass();
                return true;
            }
            long guardStart = System.Diagnostics.Stopwatch.GetTimestamp();
            bool foreign = r.guards.Any(Foreign);
            long elapsedGuard = System.Diagnostics.Stopwatch.GetTimestamp() - guardStart;
            Interlocked.Add(ref r.guardTicks, elapsedGuard);
            if (foreign) { r.enabled = false; return true; }
            if (!r.economics.AcceptGuard(elapsedGuard)) return true;
            long lookupStart = System.Diagnostics.Stopwatch.GetTimestamp();
            bool hit = r.cache.TryGet(__1, names, out var value, out var request);
            r.economics.ObserveLookup(System.Diagnostics.Stopwatch.GetTimestamp() - lookupStart);
            if (!hit)
            {
                __state = new Measurement(request, System.Diagnostics.Stopwatch.GetTimestamp(), false);
                return true;
            }
            __result = value!; return false;
        }
        catch { __state = null; r.enabled = false; return true; }
    }
    private static void Postfix(object __result, Measurement? __state)
    {
        var r = active;
        if (r?.enabled != true || __state is not Measurement measurement) return;
        try
        {
            Interlocked.Increment(ref r.nativeCalls);
            long ticks = System.Diagnostics.Stopwatch.GetTimestamp() - measurement.Start;
            Interlocked.Add(ref r.nativeTicks, ticks);
            if (measurement.Sample) r.economics.ObserveNative(ticks);
            if (measurement.Request != null && __result?.GetType() == r.immutableType && __result is IReadOnlySet<string> names)
                r.cache.Put(measurement.Request, names);
        }
        catch { r.enabled = false; }
    }
    internal object Report() => new { enabled, counters = cache.Report(), economics = economics.Report(), nativeCalls, nativeMs = nativeTicks * 1000d / System.Diagnostics.Stopwatch.Frequency, guardMs = guardTicks * 1000d / System.Diagnostics.Stopwatch.Frequency };
    internal void Stop()
    {
        enabled = false;
        if (active == this) active = null;
        foreach (var m in mutations.Append(target))
            try { harmony.Unpatch(m, HarmonyPatchType.All, Owner); } catch { }
    }
}

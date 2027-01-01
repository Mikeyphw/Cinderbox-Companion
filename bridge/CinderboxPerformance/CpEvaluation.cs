using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// Independent opt-in gates for CP03/CP04, not dependent on JSON replay.
internal sealed class CpEvaluation
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP03CP04";
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid SupportedMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpEvaluation? active;
    private readonly Harmony harmony = new(Owner);
    private readonly Dictionary<MethodBase, Target> targets = new();
    private readonly List<string> unsupported = new();
    private sealed record Target(string Id, Func<List<CodeInstruction>, ILGenerator, MethodBase, bool> Rewrite)
    {
        internal string State = "pending";
    }

    internal static CpEvaluation? Install(IModHelper helper, IMonitor monitor, bool cp03, bool cp04, out string reason)
    {
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns optimization"; return null; }
        reason = "evaluation disabled";
        if (!cp03 && !cp04) return null;
        if (active != null) { reason = "evaluation already installed"; return null; }
        CpEvaluation? adapter = null;
        try
        {
            if (helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1")
            { reason = "requires Content Patcher 2.9.1"; return null; }
            Assembly? cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (cp?.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != SupportedBuild || cp.ManifestModule.ModuleVersionId != SupportedMvid)
            { reason = "unqualified Content Patcher build"; return null; }
            adapter = new CpEvaluation();
            active = adapter;
            Type Need(string name) => cp.GetType(name, throwOnError: true)!;
            const string prefix = "ContentPatcher.Framework.";
            if (cp03)
            {
                var condition = Need(prefix + "Conditions.Condition");
                var context = Need(prefix + "Tokens.IContext");
                var tokenString = Need(prefix + "Conditions.TokenString");
                var part = tokenString.GetNestedType("TokenStringPart", BindingFlags.NonPublic)!;
                var state = Need(prefix + "ContextualState");
                adapter.Add("condition-predicate", condition.GetMethod("UpdateContext", [context]), typeof(bool),
                    (il, _, _) => CpEvaluationTransforms.Condition(il, condition));
                adapter.Add("token-join", tokenString.GetMethod("TryGetTokenText", BindingFlags.NonPublic | BindingFlags.Instance,
                    null, [context, part, state, typeof(string).MakeByRefType()], null), typeof(bool),
                    (il, gen, original) => CpEvaluationTransforms.TokenJoin(il, gen, original));
            }
            if (cp04)
            {
                var manager = Need(prefix + "PatchManager");
                var patch = Need(prefix + "Patches.IPatch");
                var loader = Need(prefix + "Patches.LoadPatch");
                var set = Need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
                var update = Need(prefix + "Conditions.ContextUpdateType");
                adapter.Add("pending-index", manager.GetMethod("UpdateContext", [typeof(IGameContentHelper), set, update]), typeof(void),
                    (il, _, original) => CpEvaluationTransforms.Pending(il, patch, original));
                adapter.Add("loader-filter", manager.GetMethod("GetCurrentLoaders", [typeof(AssetRequestedEventArgs)]),
                    typeof(IEnumerable<>).MakeGenericType(loader), (il, _, _) => CpEvaluationTransforms.Loaders(il, patch, loader));
            }
            // Per-target failure leaves the original method; unrelated targets may proceed.
            foreach (var item in adapter.targets)
            {
                if (HasForeignOwner(item.Key)) { item.Value.State = "foreign Harmony owner"; continue; }
                try
                {
                    adapter.harmony.Patch(item.Key, transpiler: new HarmonyMethod(typeof(CpEvaluation), nameof(Transpiler)));
                    if (item.Value.State != "installed") adapter.harmony.Unpatch(item.Key, HarmonyPatchType.All, Owner);
                }
                catch (Exception ex)
                {
                    item.Value.State = "refused: " + ex.GetType().Name;
                    try { adapter.harmony.Unpatch(item.Key, HarmonyPatchType.All, Owner); } catch { }
                }
            }
            reason = "evaluation targets checked";
            return adapter;
        }
        catch (Exception ex)
        {
            adapter?.Stop();
            reason = "evaluation unavailable: " + ex.GetType().Name;
            monitor.Log(reason, LogLevel.Warn);
            return null;
        }
    }

    private void Add(string id, MethodInfo? method, Type returns, Func<List<CodeInstruction>, ILGenerator, MethodBase, bool> rewrite)
    {
        if (method == null || method.ReturnType != returns || method.IsGenericMethod || method.IsStatic)
        { unsupported.Add(id); return; }
        targets.Add(method, new Target(id, rewrite));
    }

    private static bool HasForeignOwner(MethodBase method) => CpHookOwnership.HasForeign(method, Owner);

    private static IEnumerable<CodeInstruction> Transpiler(IEnumerable<CodeInstruction> instructions, ILGenerator generator, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var adapter = active;
        if (adapter == null || !adapter.targets.TryGetValue(__originalMethod, out var target)) return original;
        try
        {
            if (HasForeignOwner(__originalMethod)) { target.State = "foreign Harmony owner"; return original; }
            // CodeInstruction's copy constructor preserves labels and exception blocks.
            var candidate = original.Select(code => new CodeInstruction(code)).ToList();
            if (!target.Rewrite(candidate, generator, __originalMethod)) { target.State = "IL pattern mismatch"; return original; }
            target.State = "installed";
            return candidate;
        }
        catch (Exception ex) { target.State = "refused: " + ex.GetType().Name; return original; }
    }

    internal static bool Owns(MethodBase method, string id) =>
        active is { } adapter && adapter.targets.TryGetValue(method, out var target) &&
        target.Id == id && target.State == "installed" && !HasForeignOwner(method);

    internal static bool GroupOwnsPending() => active?.GroupActive("pending-index") == true;

    internal bool IsActive => targets.Any(t => t.Value.State == "installed" && !HasForeignOwner(t.Key));
    internal bool GroupActive(params string[] ids) =>
        ids.All(id => targets.Any(t => t.Value.Id == id && t.Value.State == "installed" && !HasForeignOwner(t.Key)));
    internal string MenuStatus()
    {
        // Status is read-only; a failed Harmony inspection must not break the menu.
        try
        {
            return string.Join("; ", targets.Select(t => t.Value.Id + ": " +
                (HasForeignOwner(t.Key) ? "foreign owner" : t.Value.State))
                .Concat(unsupported.Select(id => id + ": signature mismatch")));
        }
        catch (Exception) { return "evaluation status unavailable"; }
    }
    internal object Report(bool inspectOwnership = true) => new
    {
        targets = targets.Select(t => new { id = t.Value.Id, state = inspectOwnership && HasForeignOwner(t.Key) ? "foreign Harmony owner" : t.Value.State })
            .Concat(unsupported.Select(id => new { id, state = "signature mismatch" })).ToArray(),
        ownership = inspectOwnership ? CpHookOwnership.Describe(targets.Keys, Owner) : null,
        counters = CpEvaluationOps.Report()
    };
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var method in targets.Keys)
            try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
    }
}

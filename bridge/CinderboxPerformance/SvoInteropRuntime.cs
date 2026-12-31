using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.CompilerServices;
using System.Collections.Concurrent;
using HarmonyLib;

namespace CinderboxPerformance;

// Only optional, qualified warmup helpers are suppressed. Never suppress a
// SaveLoaded/DayStarted handler, a serializer, or a foreign cache's invalidation.
internal sealed class SvoInteropRuntime
{
    internal static readonly Guid UltraSmoothMvid = new("5ade411f-da4e-4156-a64f-688dab7f192f");
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO10";
    private const BindingFlags Static = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly Harmony harmony = new(Owner);
    private readonly Dictionary<MethodBase, Lane> lanes = new();
    private readonly List<string> refused = [];
    private readonly List<MethodBase> jitTargets = [];
    private readonly ConcurrentDictionary<RuntimeMethodHandle, byte> prepared = new();
    private long jitHits, jitNative, cpConflictsAvoided;
    private readonly List<string> cpDecisions = [];
    private MethodInfo? cpApply;
    private static SvoInteropRuntime? active;
    private FieldInfo? pbsConfig;
    private MethodInfo? vanilla;
    private sealed class Lane(string name)
    {
        internal readonly string Name = name;
        internal long Skipped, Passed;
    }

    internal static SvoInteropRuntime? Install(bool enabled)
    {
        if (!enabled || active != null) return null;
        var r = new SvoInteropRuntime();
        try
        {
            var assemblies = AppDomain.CurrentDomain.GetAssemblies();
            var pbs = assemblies.SingleOrDefault(a => a.GetName().Name == "PureBinarySave");
            var us = assemblies.SingleOrDefault(a => a.GetName().Name == "UltraSmooth");
            if (pbs?.ManifestModule.ModuleVersionId != SvoRuntime.PbsMvid ||
                us?.ManifestModule.ModuleVersionId != UltraSmoothMvid) return null;
            r.pbsConfig = pbs.GetType("PureBinarySave.Patches.SaveGamePatcher", true)!.GetField("_config", Static);
            if (r.pbsConfig?.FieldType.FullName != "PureBinarySave.ModConfig") return null;
            r.vanilla = r.pbsConfig.FieldType.GetProperty("UseVanillaXmlLoader")?.GetMethod;
            if (r.vanilla?.ReturnType != typeof(bool)) return null;
            active = r;
            r.AddCpArbitration(us);
            r.AddJit(us, "UltraSmooth.Optimizers.JitPrewarmer", "PrepareAnyMethod");
            r.AddJit(pbs, "PureBinarySave.Core.SpeculativePreloadEngine", "PreWarmJitMethods");
            r.AddJit(pbs, "PureBinarySave.Core.SpeculativePreloadEngine", "<PreWarmJitMethods>g__PrepareAllMethodsOnType|35_0");
            r.Add(us, "UltraSmooth.Optimizers.MenuPrewarmer", "PrewarmGameMenu", 1);
            r.Add(us, "UltraSmooth.Optimizers.NpcRouteCacheOptimizer", "PrewarmDailyNpcSchedules", 0);
            return r;
        }
        catch { r.Stop(); return null; }
    }

    private void AddCpArbitration(Assembly us)
    {
        try
        {
            cpApply = us.GetType("UltraSmooth.Optimizers.ContentPatcherOptimizer", true)!
                .GetMethods(Static).Single(m => m.Name == "ApplyPatches");
            if (cpApply.ReturnType != typeof(void) || Harmony.GetPatchInfo(cpApply)?.Owners.Any() == true)
            { refused.Add("CP arbitration: signature or owner mismatch"); cpApply = null; return; }
            harmony.Patch(cpApply, transpiler: new HarmonyMethod(typeof(SvoInteropRuntime), nameof(CpRegistrationTranspiler)));
        }
        catch { refused.Add("CP arbitration: installation failed"); }
    }

    private static IEnumerable<CodeInstruction> CpRegistrationTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r == null || r.cpApply != __originalMethod ||
            Harmony.GetPatchInfo(__originalMethod)?.Owners.Any(x => x != Owner) == true) return original;
        var native = typeof(Harmony).GetMethod(nameof(Harmony.Patch),
            [typeof(MethodBase), typeof(HarmonyMethod), typeof(HarmonyMethod), typeof(HarmonyMethod), typeof(HarmonyMethod)]);
        var wrapper = typeof(SvoInteropRuntime).GetMethod(nameof(RegisterCpPatch), Static)!;
        if (native?.ReturnType != typeof(MethodInfo)) return original;
        var matches = Enumerable.Range(0, Math.Max(0, original.Count - 1)).Where(i =>
            original[i].opcode == OpCodes.Callvirt && Equals(original[i].operand, native) &&
            original[i+1].opcode == OpCodes.Pop && original[i].blocks.Count == 0).ToArray();
        // All seven calls in the exact qualified UltraSmooth build discard
        // the result; never rewrite an unexpected callsite.
        if (matches.Length != 7) { r.refused.Add("CP arbitration: IL mismatch"); return original; }
        var candidate = original.Select(i => new CodeInstruction(i)).ToList();
        foreach (int i in matches) { candidate[i].opcode = OpCodes.Call; candidate[i].operand = wrapper; }
        return candidate;
    }

    private static MethodInfo? RegisterCpPatch(Harmony instance, MethodBase original, HarmonyMethod? prefix,
        HarmonyMethod? postfix, HarmonyMethod? transpiler, HarmonyMethod? finalizer)
    {
        var r = active;
        if (r != null && transpiler == null && finalizer == null)
        {
            bool Ultra(HarmonyMethod? method, string name) => method?.method?.DeclaringType?.FullName ==
                "UltraSmooth.Optimizers.ContentPatcherOptimizer" &&
                method.method.DeclaringType.Assembly.ManifestModule.ModuleVersionId == UltraSmoothMvid &&
                method.method.Name == name;
            bool cede = (prefix == null && Ultra(postfix, "ModTokenContext_Constructor_Postfix") &&
                    ScoResolutionRuntime.OwnsConstructor(original)) ||
                (postfix == null && Ultra(prefix, "ModTokenContext_UpdateContext_Prefix") && ScoContextFastRuntime.Owns(original)) ||
                (postfix == null && Ultra(prefix, "OnAssetRequested_Prefix") && ScoContextFastRuntime.Owns(original) &&
                    CpEvaluation.GroupOwnsPending()) ||
                (Ultra(prefix, "LoadSourceImage_Prefix") && Ultra(postfix, "LoadSourceImage_Postfix") && (ScoRawImageRuntime.Owns(original) || CpEvaluation.GroupOwnsPending()));
            if (cede)
            {
                r.cpDecisions.Add(original.DeclaringType?.Name + "." + original.Name + ": Cinderbox");
                Interlocked.Increment(ref r.cpConflictsAvoided); return null;
            }
        }
        // Only an exact qualified UltraSmooth overlapping prefix is ceded,
        // and only while our replacement has demonstrably installed.
        // Every other UltraSmooth hook and any failed admission stays native.
        if (r != null && prefix?.method?.DeclaringType?.FullName == "UltraSmooth.Optimizers.ContentPatcherOptimizer" &&
            prefix.method.DeclaringType.Assembly.ManifestModule.ModuleVersionId == UltraSmoothMvid &&
            postfix == null && transpiler == null && finalizer == null)
        {
            string? id = (original.DeclaringType?.FullName, original.Name, prefix.method.Name) switch
            {
                ("ContentPatcher.Framework.Conditions.Condition", "UpdateContext", "Condition_UpdateContext_Prefix") => "condition-predicate",
                ("ContentPatcher.Framework.PatchManager", "UpdateContext", "PatchManager_UpdateContext_Prefix") => "pending-index",
                _ => null
            };
            bool resolution = original.DeclaringType?.FullName == "ContentPatcher.Framework.ModTokenContext" &&
                original.Name == "GetContexts" && prefix.method.Name == "GetContexts_Prefix" &&
                ScoResolutionRuntime.OwnsTraversal(original);
            if (resolution || (id != null && CpEvaluation.Owns(original, id)))
            { r.cpDecisions.Add(original.DeclaringType?.Name + "." + original.Name + ": Cinderbox"); Interlocked.Increment(ref r.cpConflictsAvoided); return null; }
        }
        r?.cpDecisions.Add(original.DeclaringType?.Name + "." + original.Name + ": Ultra Smooth/native");
        return instance.Patch(original, prefix, postfix, transpiler, finalizer);
    }

    private void AddJit(Assembly assembly, string type, string name)
    {
        try
        {
            var method = assembly.GetType(type, true)!.GetMethods(Static).Single(m => m.Name == name);
            if (method.ContainsGenericParameters || Harmony.GetPatchInfo(method)?.Owners.Any() == true)
            { refused.Add(type + "." + name); return; }
            jitTargets.Add(method);
            try { harmony.Patch(method, transpiler: new HarmonyMethod(typeof(SvoInteropRuntime), nameof(JitTranspiler))); }
            catch { jitTargets.Remove(method); throw; }
        }
        catch { refused.Add(type + "." + name); }
    }

    private static IEnumerable<CodeInstruction> JitTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r == null || !r.jitTargets.Contains(__originalMethod) ||
            Harmony.GetPatchInfo(__originalMethod)?.Owners.Any(x => x != Owner) == true) return original;
        var native = typeof(RuntimeHelpers).GetMethod(nameof(RuntimeHelpers.PrepareMethod), [typeof(RuntimeMethodHandle)])!;
        var replacement = typeof(SvoInteropRuntime).GetMethod(nameof(PrepareOnce), Static)!;
        var matches = original.Count(i => i.opcode == OpCodes.Call && Equals(i.operand, native));
        if (matches == 0) { r.refused.Add(__originalMethod.Name + ": no single-handle JIT call"); return original; }
        return original.Select(i => i.opcode == OpCodes.Call && Equals(i.operand, native)
            ? new CodeInstruction(i) { operand = replacement } : i).ToList();
    }

    internal void PrepareQualified(RuntimeMethodHandle handle) => PrepareOnce(handle);

    private static void PrepareOnce(RuntimeMethodHandle handle)
    {
        var r = active;
        if (r != null && r.prepared.ContainsKey(handle))
        { Interlocked.Increment(ref r.jitHits); return; }
        // Native exceptions and generic overload semantics are unchanged.
        RuntimeHelpers.PrepareMethod(handle);
        if (r == null) return;
        Interlocked.Increment(ref r.jitNative);
        if (r.prepared.Count >= 4096) return;
        try
        {
            var method = MethodBase.GetMethodFromHandle(handle);
            if (method != null && !method.IsGenericMethod && !method.Module.Assembly.IsCollectible &&
                method.DeclaringType?.IsGenericType == false)
                r.prepared.TryAdd(handle, 0);
        }
        catch { }
    }

    private void Add(Assembly assembly, string type, string name, int count)
    {
        try
        {
            var method = assembly.GetType(type, true)!.GetMethods(Static)
                .Single(m => m.Name == name && m.GetParameters().Length == count);
            if (method.ReturnType != typeof(void) || !method.IsStatic || method.ContainsGenericParameters ||
                Harmony.GetPatchInfo(method)?.Owners.Any() == true)
            { refused.Add(type + "." + name); return; }
            lanes.Add(method, new Lane(type + "." + name));
            try { harmony.Patch(method, prefix: new HarmonyMethod(typeof(SvoInteropRuntime), nameof(Prefix))); }
            catch { lanes.Remove(method); throw; }
        }
        catch { refused.Add(type + "." + name); }
    }

    private static bool Prefix(MethodBase __originalMethod)
    {
        var r = active;
        if (r == null || !r.lanes.TryGetValue(__originalMethod, out var lane)) return true;
        try
        {
            var config = r.pbsConfig?.GetValue(null);
            // Recheck live PBS configuration and owner state. An unknown
            // build, changed setting or later foreign hook restores native work.
            bool skip = config != null && r.vanilla?.Invoke(config, null) is false &&
                Harmony.GetPatchInfo(__originalMethod)?.Owners.All(x => x == Owner) == true;
            if (skip) { Interlocked.Increment(ref lane.Skipped); return false; }
        }
        catch { }
        Interlocked.Increment(ref lane.Passed);
        return true;
    }

    internal object Report() => new
    {
        ultraSmoothMvid = UltraSmoothMvid.ToString(), cpConflictsAvoided = Interlocked.Read(ref cpConflictsAvoided), cpDecisions = cpDecisions.ToArray(), refused = refused.ToArray(),
        jit = new { hits = Interlocked.Read(ref jitHits), native = Interlocked.Read(ref jitNative), entries = prepared.Count,
            targets = jitTargets.Select(m => m.Name).ToArray() },
        warmups = lanes.Values.Select(l => new { name = l.Name, skipped = Interlocked.Read(ref l.Skipped),
            native = Interlocked.Read(ref l.Passed) }).ToArray()
    };

    internal void Stop()
    {
        if (active == this) active = null;
        if (cpApply != null) try { harmony.Unpatch(cpApply, HarmonyPatchType.All, Owner); } catch { }
        foreach (var target in lanes.Keys.Concat(jitTargets))
            try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

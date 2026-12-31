using System.Collections;
using System.Diagnostics;
using System.Linq.Expressions;
using System.Reflection;
using System.Reflection.Emit;
using System.Text.Json;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

// GCO01–05: no hard reference to G-Core or game assemblies. Observations are
// independent of mutation admission. The supported contract is source-mapped
// with separate reviewed and experimental source-shape admission.
internal sealed class GcoRuntime
{
    internal const string ModId = "K4rthus.StardewGCore";
    internal const string Owner = "Mikeyphw.CinderboxPerformance.GCO";
    private const BindingFlags All = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance;
    private static GcoRuntime? active;
    private readonly Harmony harmony = new(Owner);
    private readonly IModHelper helper;
    private readonly PerformanceConfig config;
    private readonly Dictionary<MethodBase, Metric> metrics = new();
    private readonly List<MethodBase> installed = new();
    private readonly Dictionary<MethodBase, DispatchTarget> dispatch = new();
    private readonly Dictionary<string, string> states = new(StringComparer.Ordinal);
    private readonly Dictionary<MethodBase, bool> applied = new();
    private readonly Assembly assembly;
    private readonly string version;
    private string? fingerprint;
    private string admissionMode = "refused";
    private bool identityReviewed;
    private bool admitted, spatialActive, roofActive, capActive, dispatchActive;
    private FieldInfo? litterField, roofField;
    private MethodInfo? find, updateLitter, drawLitter, addRoof, solid;
    private Type? pixelType;
    private object? spatial;
    private Action? spatialClear, spatialFinish;
    private Func<int, GcoBounds>? viewport;
    private long dispatchCalls, directCalls, skippedCalls, spatialQueries, spatialCandidates, spatialNative, roofStores, roofHits, roofMisses, roofRefusals;
    private int launchThread;
    private bool stopped;
    private readonly string[] names = ["GCO01", "GCO02", "GCO03", "GCO04-cap", "GCO04-spatial", "GCO05"];

    private sealed class Metric
    {
        internal long Count, Ticks, Max, Exceptions, Allocated;
        internal void Add(long start, long allocation, bool exception)
        {
            long elapsed = Stopwatch.GetTimestamp() - start;
            Interlocked.Increment(ref Count);
            Interlocked.Add(ref Ticks, elapsed);
            Interlocked.Add(ref Allocated, Math.Max(0, GC.GetAllocatedBytesForCurrentThread() - allocation));
            if (exception) Interlocked.Increment(ref Exceptions);
            for (long old = Interlocked.Read(ref Max); elapsed > old; old = Interlocked.Read(ref Max))
                if (Interlocked.CompareExchange(ref Max, elapsed, old) == old) break;
        }
        internal object Report() => new { calls = Interlocked.Read(ref Count), totalMs = Interlocked.Read(ref Ticks) * 1000d / Stopwatch.Frequency,
            maxMs = Interlocked.Read(ref Max) * 1000d / Stopwatch.Frequency, allocatedBytes = Interlocked.Read(ref Allocated),
            exceptions = Interlocked.Read(ref Exceptions) };
    }
    private readonly record struct Sample(Metric? Metric, long Start, long Allocation);
    private sealed class DispatchTarget(MethodInfo target, MethodInfo getter, MethodInfo method, MethodInfo name, MethodInfo guard, string suffix, PropertyInfo argument)
    {
        internal readonly MethodInfo Target = target, Getter = getter, Method = method, Name = name, Guard = guard;
        internal readonly string Suffix = suffix;
        internal readonly PropertyInfo Argument = argument;
        internal object? Plan;
        internal MethodInfo[] Dependencies = [];
        internal bool Refused;
    }

    private GcoRuntime(IModHelper helper, IMonitor monitor, PerformanceConfig config, Assembly assembly, string version)
    {
        this.helper = helper; this.config = config.Copy(); this.assembly = assembly; this.version = version;
        launchThread = Environment.CurrentManagedThreadId;
        foreach (var name in names) states[name] = "disabled";
    }

    internal static GcoRuntime? Install(IModHelper helper, IMonitor monitor, PerformanceConfig config, out string reason)
    {
        reason = "G-Core absent";
        GcoRuntime? runtime = null;
        try
        {
            var manifest = helper.ModRegistry.Get(ModId)?.Manifest;
            if (manifest == null) return null;
            reason = "G-Core entry assembly missing or ambiguous";
            if (!string.Equals(manifest.EntryDll, "StardewGCore.dll", StringComparison.OrdinalIgnoreCase)) return null;
            var matches = AppDomain.CurrentDomain.GetAssemblies().Where(a => !a.IsDynamic && a.GetName().Name == "StardewGCore").ToArray();
            if (matches.Length != 1 || active != null) return null;
            runtime = new(helper, monitor, config, matches[0], manifest.Version.ToString());
            active = runtime;
            runtime.Discover();
            runtime.Admit();
            helper.Events.GameLoop.OneSecondUpdateTicked += runtime.OnSecond;
            helper.Events.GameLoop.DayStarted += runtime.OnReset;
            helper.Events.GameLoop.ReturnedToTitle += runtime.OnContentReset;
            helper.Events.Player.Warped += runtime.OnWarp;
            helper.Events.Content.AssetsInvalidated += runtime.OnContentReset;
            reason = runtime.admitted ? runtime.admissionMode + "; hooks individually shape/ownership checked" :
                "inventory only; reviewed fingerprint mismatch or unsupported experimental identity";
            return runtime;
        }
        catch (Exception ex)
        {
            runtime?.Stop();
            reason = "G-Core adapter refused: " + ex.GetType().Name;
            return null;
        }
    }

    private static MethodInfo? Unique(Type? type, string name)
    {
        var matches = type?.GetMethods(All | BindingFlags.DeclaredOnly).Where(m => m.Name == name).ToArray();
        return matches?.Length == 1 ? matches[0] : null;
    }

    private void Discover()
    {
        var entry = assembly.GetType("ValleyTools.ModEntry");
        var feature = assembly.GetType("ValleyTools.Framework.FeatureModule");
        var specials = assembly.GetType("ValleyTools.Features.SpecialsModule");
        var info = assembly.GetType("ValleyTools.Features.InfoModule");
        var getter = Unique(entry, "get_Modules");
        var guard = Unique(entry, "Guard");
        var name = Unique(feature, "get_Name");
        var all = new HashSet<MethodBase>();
        void Observe(MethodInfo? m)
        {
            if (m != null && !m.IsAbstract && !m.ContainsGenericParameters && GcoIdentity.MethodHash(m) != null)
            { all.Add(m); metrics.TryAdd(m, new Metric()); }
        }
        void AddDispatch(MethodInfo? target, string methodName, string suffix, string argument)
        {
            var method = Unique(feature, methodName);
            if (target == null || method == null || getter == null || guard == null || name == null ||
                target.IsStatic || target.DeclaringType != entry || target.ReturnType != typeof(void) ||
                getter.ReturnType != feature!.MakeArrayType() || guard.ReturnType != typeof(void) ||
                !guard.GetParameters().Select(p => p.ParameterType).SequenceEqual(new[] { typeof(string), typeof(Action) }) ||
                name.ReturnType != typeof(string) || method.ReturnType != typeof(void)) return;
            var args = target.GetParameters();
            if (args.Length != 2 || method.GetParameters().Length != 1) return;
            var property = args[1].ParameterType.GetProperty(argument, BindingFlags.Public | BindingFlags.Instance);
            if (property?.GetMethod == null || property.PropertyType != method.GetParameters()[0].ParameterType) return;
            dispatch.Add(target, new(target, getter, method, name, guard, suffix, property));
            Observe(target); all.Add(getter); all.Add(guard); all.Add(method);
        }
        AddDispatch(Unique(entry, "OnUpdateTicked"), "Update", "", "Ticks");
        AddDispatch(Unique(entry, "OnRenderedWorld"), "RenderedWorld", " world drawing", "SpriteBatch");
        AddDispatch(Unique(entry, "OnRenderedStep"), "RenderedSorted", " world drawing", "SpriteBatch");
        var hud = entry?.GetMethods(All | BindingFlags.DeclaredOnly).Where(m => m.Name.StartsWith("<Entry>", StringComparison.Ordinal)
            && m.GetParameters().Length == 2 && m.GetParameters()[1].ParameterType.FullName == "StardewModdingAPI.Events.RenderedHudEventArgs").ToArray();
        if (hud?.Length == 1) AddDispatch(hud[0], "RenderedHud", " HUD", "SpriteBatch");

        find = Unique(specials, "FindLitter"); updateLitter = Unique(specials, "UpdateLitter"); drawLitter = Unique(specials, "DrawLitter");
        addRoof = Unique(specials, "AddRoofLitter");
        litterField = specials?.GetField("litter", All);
        roofField = specials?.GetField("roofPixels", All);
        var solids = specials?.GetMethods(All | BindingFlags.DeclaredOnly)
            .Where(m => m.Name.StartsWith("<AddRoofLitter>g__Solid|", StringComparison.Ordinal)).ToArray();
        if (solids?.Length == 1) solid = solids[0];
        foreach (string method in new[] { "FindLitter", "UpdateLitter", "DrawLitter", "AddRoofLitter", "UpdateWind", "UpdateMotes",
            "UpdateFireflies", "DrawAmbience", "SettleMote", "FindPuddles", "UpdatePuddles", "DrawPuddles", "DrawWorld_ReflectPrefix",
            "DrawWater_ReflectPostfix" }) Observe(Unique(specials, method));
        foreach (string method in new[] { "Update", "RenderedHud", "UpdateXp", "DrawXpBar", "DrawItemCard" }) Observe(Unique(info, method));
        if (solid != null) all.Add(solid);
        if (specials != null)
            foreach (var method in specials.GetMethods(All | BindingFlags.DeclaredOnly))
                if (!method.IsAbstract && !method.ContainsGenericParameters && GcoIdentity.MethodHash(method) != null)
                    all.Add(method);
        if (feature != null)
            foreach (var type in assembly.GetTypes().Where(t => t != feature && feature.IsAssignableFrom(t)))
                foreach (var method in type.GetMethods(All | BindingFlags.DeclaredOnly))
                    if (method.Name is "get_Name" or "Update" or "RenderedWorld" or "RenderedSorted" or "RenderedHud"
                        && !method.IsAbstract && !method.ContainsGenericParameters && GcoIdentity.MethodHash(method) != null)
                        all.Add(method);

        // MVID and IL are captured from the actual (possibly SMAPI-rewritten) assembly.
        // Bind to the runtime and the relevant loaded dependencies too.
        string binding = string.Join("|", "gco-source-contract-v1", version, assembly.ManifestModule.ModuleVersionId,
            typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId, typeof(Harmony).Assembly.ManifestModule.ModuleVersionId, Environment.Version,
            string.Join(",", AppDomain.CurrentDomain.GetAssemblies().Where(a => !a.IsDynamic &&
                a.GetName().Name is "Stardew Valley" or "MonoGame.Framework" or "xTile")
                .Select(a => a.GetName().Name + ":" + a.ManifestModule.ModuleVersionId).OrderBy(x => x, StringComparer.Ordinal)));
        fingerprint = GcoIdentity.Fingerprint(binding, all);
        states["GCO01"] = "runtime inventory captured";
    }

    private static bool Foreign(MethodBase method)
    {
        try
        {
            var patches = Harmony.GetPatchInfo(method);
            return patches != null && patches.Prefixes.Concat(patches.Postfixes).Concat(patches.Transpilers).Concat(patches.Finalizers)
                .Any(p => p.owner != Owner || p.PatchMethod.DeclaringType != typeof(GcoRuntime));
        }
        catch { return true; }
    }
    private bool GameThread => Environment.CurrentManagedThreadId == launchThread;
    private void Admit()
    {
        identityReviewed = GcoIdentity.Approved(fingerprint, config.GCoreApprovedFingerprint);
        admissionMode = GcoIdentity.Admission(fingerprint, config.GCoreApprovedFingerprint, version, config.GCoreExperimentalAdmission);
        admitted = admissionMode != "refused";
        if (config.GCoreProfiling)
        {
            int count = 0;
            foreach (var method in metrics.Keys.ToArray())
            {
                if (Foreign(method)) continue;
                try
                {
                    harmony.Patch(method, prefix: Hook(nameof(ProfilePrefix)), finalizer: Hook(nameof(ProfileFinalizer)));
                    installed.Add(method); count++;
                }
                catch { }
            }
            states["GCO01"] = $"profile hooks: {count}/{metrics.Count}";
        }
        if (!admitted)
        {
            if (config.GCoreDispatchFilter) states["GCO02"] = "refused: runtime admission";
            if (config.GCoreDispatchDelegates) states["GCO03"] = "refused: runtime admission";
            if (config.GCoreLitterCap) states["GCO04-cap"] = "refused: runtime admission";
            if (config.GCoreLitterSpatial) states["GCO04-spatial"] = "refused: runtime admission";
            if (config.GCoreRoofCache) states["GCO05"] = "refused: runtime admission";
            return;
        }
        if (config.GCoreDispatchFilter || config.GCoreDispatchDelegates)
        {
            int count = 0;
            foreach (var d in dispatch.Values)
            {
                if (!GcoIdentity.Empty(d.Method) || Foreign(d.Getter) || Foreign(d.Guard) || Foreign(d.Method)) continue;
                if (PatchTranspiler(d.Target, nameof(DispatchTranspiler))) count++;
            }
            dispatchActive = count > 0;
            states["GCO02"] = config.GCoreDispatchFilter ? $"{count} dispatch sites; empty base hooks only" : "disabled";
            states["GCO03"] = config.GCoreDispatchDelegates ? $"{count} dispatch sites; constant labels and guarded cached delegates where admitted" : "disabled";
        }
        if (config.GCoreLitterCap)
        {
            if (find != null && LitterShape() && PatchTranspiler(find, nameof(CapTranspiler))) capActive = true;
            states["GCO04-cap"] = capActive ? "active: first 5000 in original generation order" : "refused: shape or ownership";
        }
        if (config.GCoreLitterSpatial)
        {
            if (find != null && updateLitter != null && drawLitter != null && !Foreign(find) &&
                Unique(assembly.GetType("ValleyTools.Features.SpecialsModule"), "SettleMote") is { } settle && !Foreign(settle) && LitterShape() && PrepareSpatial() &&
                PatchTranspiler(updateLitter, nameof(SpatialTranspiler)) && PatchTranspiler(drawLitter, nameof(SpatialTranspiler)))
            {
                try
                {
                    harmony.Patch(updateLitter, prefix: Hook(nameof(SpatialPrefix)), finalizer: Hook(nameof(SpatialFinalizer)));
                    spatialActive = true;
                }
                catch { spatialActive = false; }
            }
            states["GCO04-spatial"] = spatialActive ? "active: original order, native physics, moving candidates reindexed" : "refused: shape or ownership";
        }
        if (config.GCoreRoofCache)
        {
            if (RoofShape() && !Foreign(solid!) && !Foreign(addRoof!) &&
                PatchTranspiler(solid!, nameof(SolidTranspiler)) && PatchTranspiler(addRoof!, nameof(RoofTranspiler)))
            {
                try
                {
                    harmony.Patch(addRoof!, prefix: Hook(nameof(RoofPrefix)));
                    roofActive = ClearRoof();
                }
                catch { roofActive = false; }
            }
            states["GCO05"] = roofActive ? "active: 2 MiB / 128-entry opacity cache" : "refused: shape or ownership";
        }
    }
    private static HarmonyMethod Hook(string name) => new(typeof(GcoRuntime), name);
    private bool PatchTranspiler(MethodInfo method, string name)
    {
        if (Foreign(method)) return false;
        try
        {
            applied[method] = false;
            var hook = Hook(name);
            harmony.Patch(method, transpiler: hook);
            if (applied.TryGetValue(method, out bool ok) && ok) { installed.Add(method); return true; }
            harmony.Unpatch(method, AccessTools.Method(typeof(GcoRuntime), name));
        }
        catch { try { harmony.Unpatch(method, AccessTools.Method(typeof(GcoRuntime), name)); } catch { } }
        return false;
    }
    private static void ProfilePrefix(MethodBase __originalMethod, out Sample __state)
    {
        __state = default;
        try
        {
            if (active is { stopped: false } r && r.metrics.TryGetValue(__originalMethod, out var metric))
                __state = new(metric, Stopwatch.GetTimestamp(), GC.GetAllocatedBytesForCurrentThread());
        }
        catch { }
    }
    private static Exception? ProfileFinalizer(Exception? __exception, Sample __state)
    {
        try { __state.Metric?.Add(__state.Start, __state.Allocation, __exception != null); } catch { }
        return __exception;
    }

    // Scope the transformation to the single module array load in each known
    // event body. No global getter patch: other callers see the original array.
    private static IEnumerable<CodeInstruction> DispatchTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var code = instructions.ToList();
        var r = active;
        if (r == null || !r.dispatch.TryGetValue(__originalMethod, out var d)) return code;
        var matches = code.Select((v, i) => (v, i)).Where(x => x.v.Calls(d.Getter)).ToArray();
        if (matches.Length != 1 || matches[0].v.blocks.Count != 0 || code.Count(i => i.Calls(d.Guard)) != 1) return code;
        int index = matches[0].i;
        // Native getter must be called directly on this event-handler instance.
        if (index == 0 || code[index - 1].opcode != OpCodes.Ldarg_0) return code;
        var generic = AccessTools.Method(typeof(GcoRuntime), nameof(DispatchModules)).MakeGenericMethod(
            d.Getter.ReturnType.GetElementType()!, d.Target.DeclaringType!, d.Argument.DeclaringType!, d.Argument.PropertyType);
        code.InsertRange(index + 1, [new(OpCodes.Ldarg_0), new(OpCodes.Ldarg_2), new(OpCodes.Ldc_I4, d.Target.MetadataToken), new(OpCodes.Call, generic)]);
        r.applied[__originalMethod] = true;
        return code;
    }
    private static TModule[] DispatchModules<TModule, TEntry, TEvent, TArg>(TModule[] modules, TEntry entry, TEvent e, int token)
        where TModule : class where TEntry : class
    {
        var r = active;
        if (r == null || !r.dispatchActive || !r.GameThread) return modules;
        DispatchTarget? d = null;
        foreach (var target in r.dispatch.Values)
            if (target.Target.MetadataToken == token) { d = target; break; }
        if (d == null || d.Refused || !r.applied.GetValueOrDefault(d.Target)) return modules;
        GcoDispatchPlan<TModule, TEntry, TArg>? plan;
        TArg argument = default!;
        bool direct;
        try
        {
            plan = d.Plan as GcoDispatchPlan<TModule, TEntry, TArg>;
            if (plan == null || !plan.Matches(modules))
            {
                if (Foreign(d.Target) || Foreign(d.Method) || Foreign(d.Guard) || Foreign(d.Getter))
                { d.Refused = true; return modules; }
                // A new registry or a replaced instance invalidates the old plan.
                plan = new(modules, d.Method, d.Name, d.Guard, d.Suffix, r.config.GCoreDispatchFilter, r.config.GCoreDispatchDelegates, Foreign);
                d.Plan = plan;
                d.Dependencies = plan.Dependencies;
            }
            direct = plan.CanDirect && r.config.GCoreDispatchDelegates;
            if (direct) argument = EventReader<TEvent, TArg>.Read(d.Argument, e);
        }
        catch { d.Refused = true; return modules; }
        Interlocked.Increment(ref r.dispatchCalls);
        Interlocked.Add(ref r.skippedCalls, plan.Skipped);
        if (!direct) return plan.Filtered;
        Interlocked.Increment(ref r.directCalls);
        // Never replay the original after the first guarded call: doing so
        // would duplicate gameplay effects. Native Guard handles feature errors.
        plan.Run(entry, argument);
        return Array.Empty<TModule>();
    }
    private static class EventReader<TEvent, TArg>
    {
        private static readonly Dictionary<PropertyInfo, Func<TEvent, TArg>> readers = new();
        internal static TArg Read(PropertyInfo property, TEvent value)
        {
            if (!readers.TryGetValue(property, out var read))
                readers[property] = read = (Func<TEvent, TArg>)property.GetMethod!.CreateDelegate(typeof(Func<TEvent, TArg>));
            return read(value);
        }
    }

    private bool LitterShape() => litterField?.IsStatic == true && litterField.FieldType.IsGenericType &&
        litterField.FieldType.GetGenericTypeDefinition() == typeof(List<>) && litterField.FieldType.GetGenericArguments()[0].IsClass;
    private static IEnumerable<CodeInstruction> CapTranspiler(IEnumerable<CodeInstruction> instructions, ILGenerator generator, MethodBase __originalMethod)
    {
        var code = instructions.ToList();
        var r = active;
        if (r?.litterField == null || __originalMethod != r.find || r.find.ReturnType != typeof(void) || __originalMethod.GetMethodBody() == null) return code;
        var listType = r.litterField.FieldType;
        var add = listType.GetMethod("Add");
        var count = listType.GetProperty("Count")?.GetMethod;
        var trim = listType.GetMethod("RemoveRange");
        if (add == null || count == null || trim == null || code.Count(i => i.Calls(trim)) != 1 ||
            code.Count(i => IntegerConstant(i, 5000)) < 2) return code;
        var sites = code.Select((v, i) => (v, i)).Where(x => x.v.Calls(add)).Select(x => x.i).ToArray();
        // Source has exactly two Add sites (initial scatter and under-tree
        // scatter). The latter may be inside the enumerator's try/finally.
        // Never emit ret inside EH. Native tree/roof loops and the final trim
        // already enforce the cap when the initial scatter did not fill it.
        int firstException = code.FindIndex(i => i.blocks.Count != 0);
        if (sites.Length != 2 || (firstException >= 0 && sites[0] >= firstException)) return code;
        var safeSites = sites.Where(i => firstException < 0 || i < firstException).ToArray();
        for (int i = safeSites.Length - 1; i >= 0; i--)
        {
            Label next = generator.DefineLabel();
            var continuation = new CodeInstruction(OpCodes.Nop); continuation.labels.Add(next);
            code.InsertRange(safeSites[i] + 1, [new(OpCodes.Call, AccessTools.Method(typeof(GcoRuntime), nameof(CapEnabled))), new(OpCodes.Brfalse, next), new(OpCodes.Ldsfld, r.litterField), new(OpCodes.Callvirt, count),
                new(OpCodes.Ldc_I4, 5000), new(OpCodes.Blt, next), new(OpCodes.Ret), continuation]);
        }
        r.applied[__originalMethod] = true;
        return code;
    }

    private static bool IntegerConstant(CodeInstruction i, int value) =>
        (i.opcode == OpCodes.Ldc_I4 || i.opcode == OpCodes.Ldc_I4_S) &&
        (i.operand is int n && n == value || i.operand is sbyte b && b == value || i.operand is byte u && u == value);

    private static bool CapEnabled() => active is { capActive: true } r && r.GameThread;

    private static MemberExpression Member(Expression e, string name) => Expression.PropertyOrField(e, name);
    private bool PrepareSpatial()
    {
        try
        {
            var element = litterField!.FieldType.GetGenericArguments()[0];
            var game = AppDomain.CurrentDomain.GetAssemblies().Select(a => a.GetType("StardewValley.Game1")).Where(t => t != null).Single()!;
            var field = game.GetField("viewport", All);
            var property = game.GetProperty("viewport", All);
            Expression access = field?.IsStatic == true ? Expression.Field(null, field) :
                property?.GetMethod?.IsStatic == true ? Expression.Property(null, property) :
                throw new InvalidOperationException("viewport unavailable");
            var local = Expression.Variable(access.Type, "view");
            var margin = Expression.Parameter(typeof(int), "margin");
            var m = Expression.Convert(margin, typeof(float));
            Expression x = Expression.Convert(Member(local, "X"), typeof(float));
            Expression y = Expression.Convert(Member(local, "Y"), typeof(float));
            Expression w = Expression.Convert(Member(local, "Width"), typeof(float));
            Expression h = Expression.Convert(Member(local, "Height"), typeof(float));
            var ctor = typeof(GcoBounds).GetConstructor([typeof(float), typeof(float), typeof(float), typeof(float)])!;
            var bounds = Expression.New(ctor, Expression.Subtract(x, m), Expression.Subtract(y, m),
                Expression.Add(Expression.Add(x, w), m), Expression.Add(Expression.Add(y, h), m));
            viewport = Expression.Lambda<Func<int, GcoBounds>>(Expression.Block([local], Expression.Assign(local, access), bounds), margin).Compile();
            AccessTools.Method(typeof(GcoRuntime), nameof(CreateSpatial)).MakeGenericMethod(element).Invoke(this, null);
            return spatial != null;
        }
        catch { return false; }
    }

    private void CreateSpatial<T>() where T : class
    {
        var item = Expression.Parameter(typeof(T), "item");
        var position = Member(item, "Pos");
        var x = Expression.Lambda<Func<T, float>>(Expression.Convert(Member(position, "X"), typeof(float)), item).Compile();
        var y = Expression.Lambda<Func<T, float>>(Expression.Convert(Member(position, "Y"), typeof(float)), item).Compile();
        var index = new GcoSpatialIndex<T>(x, y);
        spatial = index; spatialClear = index.Clear; spatialFinish = index.FinishUpdate;
    }

    private static IEnumerable<CodeInstruction> SpatialTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var code = instructions.ToList();
        var r = active;
        if (r?.litterField == null || (r.updateLitter != __originalMethod && r.drawLitter != __originalMethod)) return code;
        var get = r.litterField.FieldType.GetMethod("GetEnumerator", Type.EmptyTypes);
        if (get == null) return code;
        var sites = code.Select((v, i) => (v, i)).Where(x => x.i > 0 && x.v.Calls(get) &&
            code[x.i - 1].opcode == OpCodes.Ldsfld && Equals(code[x.i - 1].operand, r.litterField)).ToArray();
        if (sites.Length != 1 || sites[0].v.labels.Count != 0 || sites[0].v.blocks.Count != 0) return code;
        bool update = __originalMethod == r.updateLitter;
        int margin = update ? 128 : 64;
        if (code.Skip(sites[0].i + 1).Count(i => IntegerConstant(i, margin)) < 4) return code;
        var generic = AccessTools.Method(typeof(GcoRuntime), nameof(SpatialList)).MakeGenericMethod(r.litterField.FieldType.GetGenericArguments()[0]);
        code.InsertRange(sites[0].i, [new(OpCodes.Ldc_I4, margin), new(OpCodes.Ldc_I4, update ? 1 : 0), new(OpCodes.Call, generic)]);
        r.applied[__originalMethod] = true;
        return code;
    }
    private bool spatialUpdating, spatialInvalidate;
    private static List<T> SpatialList<T>(List<T> list, int margin, bool update) where T : class
    {
        var r = active;
        if (r == null || !r.spatialActive || !r.GameThread || r.spatial is not GcoSpatialIndex<T> index || r.viewport == null) return list;
        if (r.spatialUpdating) { r.spatialInvalidate = true; return list; }
        try
        {
            var selected = index.Query(list, r.viewport(margin));
            if (update) r.spatialUpdating = true;
            Interlocked.Increment(ref r.spatialQueries);
            Interlocked.Add(ref r.spatialNative, list.Count);
            Interlocked.Add(ref r.spatialCandidates, selected.Count);
            return selected;
        }
        catch { index.Clear(); return list; }
    }
    private static void SpatialPrefix(out bool __state) => __state = active is { spatialUpdating: false };
    private static Exception? SpatialFinalizer(Exception? __exception, bool __state)
    {
        var r = active;
        if (__state && r?.spatialUpdating == true && r.GameThread)
        {
            r.spatialUpdating = false;
            if (r.spatialInvalidate || __exception != null) r.spatialClear?.Invoke();
            else r.spatialFinish?.Invoke();
            r.spatialInvalidate = false;
        }
        return __exception;
    }

    private bool RoofShape()
    {
        try
        {
            if (roofField?.IsStatic != true || addRoof == null || solid == null || !roofField.FieldType.IsGenericType ||
                roofField.FieldType.GetGenericTypeDefinition() != typeof(Dictionary<,>)) return false;
            var types = roofField.FieldType.GetGenericArguments();
            if (!types[0].IsGenericType || types[0].GetGenericTypeDefinition() != typeof(ValueTuple<,>) ||
                types[0].GetGenericArguments()[0].FullName != "Microsoft.Xna.Framework.Graphics.Texture2D" ||
                types[0].GetGenericArguments()[1].FullName != "Microsoft.Xna.Framework.Rectangle") return false;
            if (!types[1].IsArray || types[1].GetArrayRank() != 1) return false;
            if (!RoofReferencesSafe(roofField, addRoof)) return false;
            pixelType = types[1].GetElementType()!;
            if (!pixelType.IsValueType || pixelType.FullName != "Microsoft.Xna.Framework.Color") return false;
            return (bool)typeof(GcoRoofPixels<>).MakeGenericType(pixelType).GetMethod("Prepare", All)!.Invoke(null, null)!;
        }
        catch { return false; }
    }
    private static bool RoofReferencesSafe(FieldInfo field, MethodInfo producer)
    {
        try
        {
            var root = field.DeclaringType!;
            var clear = field.FieldType.GetMethod("Clear", Type.EmptyTypes);
            if (clear == null) return false;
            var pending = new Stack<Type>();
            pending.Push(root);
            while (pending.TryPop(out var type))
            {
                foreach (var nested in type.GetNestedTypes(All)) pending.Push(nested);
                var methods = type.GetMethods(All | BindingFlags.DeclaredOnly).Cast<MethodBase>()
                    .Concat(type.GetConstructors(All | BindingFlags.DeclaredOnly));
                foreach (var method in methods)
                {
                    if (method.GetMethodBody() == null || method == producer) continue;
                    // Most methods never mention this field; avoid decoding them.
                    var bytes = method.GetMethodBody()!.GetILAsByteArray();
                    if (bytes == null || bytes.AsSpan().IndexOf(BitConverter.GetBytes(field.MetadataToken)) < 0) continue;
                    var code = PatchProcessor.GetOriginalInstructions(method);
                    for (int i = 0; i < code.Count; i++)
                    {
                        if (code[i].operand is not FieldInfo reference || reference.Module != field.Module ||
                            reference.MetadataToken != field.MetadataToken) continue;
                        if (method.Name == ".cctor" && method.IsStatic && type == root && code[i].opcode == OpCodes.Stsfld) continue;
                        if (code[i].opcode == OpCodes.Ldsfld && i + 1 < code.Count && code[i + 1].Calls(clear) && !Foreign(method)) continue;
                        return false;
                    }
                }
            }
            return true;
        }
        catch { return false; }
    }
    private static IEnumerable<CodeInstruction> SolidTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var code = instructions.ToList();
        var r = active;
        if (r?.pixelType == null || r.solid != __originalMethod) return code;
        var alpha = r.pixelType.GetProperty("A")?.GetMethod;
        if (alpha == null) return code;
        var sites = code.Select((v, i) => (v, i)).Where(x => x.i > 0 && x.v.Calls(alpha) &&
            code[x.i - 1].opcode == OpCodes.Ldelema && Equals(code[x.i - 1].operand, r.pixelType)).ToArray();
        if (sites.Length != 1 || sites[0].v.labels.Count != 0 || sites[0].v.blocks.Count != 0 ||
            code[sites[0].i - 1].blocks.Count != 0) return code;
        int i = sites[0].i;
        // Only the source's >220 opacity predicate may consume these tokens.
        if (i + 1 >= code.Count || code[i + 1].opcode != OpCodes.Ldc_I4 || !Equals(code[i + 1].operand, 220)) return code;
        var helper = typeof(GcoRoofPixels<>).MakeGenericType(r.pixelType).GetMethod("ReadAlpha", All);
        code[i - 1].opcode = OpCodes.Call; code[i - 1].operand = helper;
        code.RemoveAt(i);
        r.applied[__originalMethod] = true;
        return code;
    }
    private static IEnumerable<CodeInstruction> RoofTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var code = instructions.ToList();
        var r = active;
        if (r?.roofField == null || r.pixelType == null || r.addRoof != __originalMethod) return code;
        var t = r.roofField.FieldType;
        var set = t.GetMethod("set_Item"); var get = t.GetMethod("TryGetValue");
        if (set == null || get == null) return code;
        var writes = code.Where(x => x.Calls(set)).ToArray();
        var reads = code.Where(x => x.Calls(get)).ToArray();
        if (writes.Length != 1 || reads.Length != 1 ||
            code.Count(i => i.opcode == OpCodes.Ldsfld && Equals(i.operand, r.roofField)) != 2) return code;
        var key = t.GetGenericArguments()[0];
        writes[0].opcode = OpCodes.Call; writes[0].operand = AccessTools.Method(typeof(GcoRuntime), nameof(StoreRoof)).MakeGenericMethod(key, r.pixelType);
        reads[0].opcode = OpCodes.Call; reads[0].operand = AccessTools.Method(typeof(GcoRuntime), nameof(ReadRoof)).MakeGenericMethod(key, r.pixelType);
        r.applied[__originalMethod] = true;
        return code;
    }
    private static bool ReadRoof<TKey, TPixel>(Dictionary<TKey, TPixel[]> cache, TKey key, out TPixel[]? pixels)
        where TKey : notnull where TPixel : struct
    {
        bool hit = cache.TryGetValue(key, out pixels);
        if (active is { } r)
        {
            if (hit) Interlocked.Increment(ref r.roofHits); else Interlocked.Increment(ref r.roofMisses);
        }
        return hit;
    }
    private static void StoreRoof<TKey, TPixel>(Dictionary<TKey, TPixel[]> cache, TKey key, TPixel[] pixels)
        where TKey : notnull where TPixel : struct
    {
        var r = active;
        if (r?.roofActive != true || !r.GameThread) { cache[key] = pixels; return; }
        if (GcoRoofPixels<TPixel>.Store(cache, key, pixels)) Interlocked.Increment(ref r.roofStores);
        else Interlocked.Increment(ref r.roofRefusals); // current call still owns native array
    }
    private static void RoofPrefix()
    {
        var r = active;
        if (r?.roofActive == true && (Foreign(r.addRoof!) || Foreign(r.solid!) || !r.GameThread))
        {
            r.ClearRoof(); r.roofActive = false; r.states["GCO05"] = "disabled: owner/thread changed";
        }
    }
    private bool ClearRoof()
    {
        try { if (roofField?.GetValue(null) is IDictionary cache) { cache.Clear(); return true; } }
        catch { }
        return false;
    }

    private void ResetSpatial()
    {
        if (spatialUpdating) spatialInvalidate = true; else spatialClear?.Invoke();
    }
    private void OnWarp(object? sender, StardewModdingAPI.Events.WarpedEventArgs e) { if (e.IsLocalPlayer) ResetSpatial(); }
    private void OnReset(object? sender, EventArgs e) => ResetSpatial();
    private void OnContentReset(object? sender, EventArgs e)
    {
        ResetSpatial();
        if (roofActive && !ClearRoof()) { roofActive = false; states["GCO05"] = "disabled: cache reset failed"; }
    }
    private void OnSecond(object? sender, EventArgs e)
    {
        if (stopped || !admitted) return;
        foreach (var d in dispatch.Values)
            if (!d.Refused && (Foreign(d.Target) || Foreign(d.Getter) || d.Dependencies.Any(Foreign))) { d.Refused = true; d.Plan = null; }
        if (capActive && find != null && Foreign(find))
        {
            // Remove only our mutating transpiler; native/profiling hooks remain.
            try { harmony.Unpatch(find, AccessTools.Method(typeof(GcoRuntime), nameof(CapTranspiler))); } catch { }
            capActive = false; states["GCO04-cap"] = "disabled: owner changed";
        }
        if (spatialActive && new[] { find, updateLitter, drawLitter, Unique(assembly.GetType("ValleyTools.Features.SpecialsModule"), "SettleMote") }
            .Any(m => m == null || Foreign(m)))
        { spatialActive = false; ResetSpatial(); states["GCO04-spatial"] = "disabled: owner changed"; }
        if (roofActive && (Foreign(addRoof!) || Foreign(solid!)))
        { ClearRoof(); roofActive = false; states["GCO05"] = "disabled: owner changed"; }
    }
    internal bool AnyActive => dispatchActive || capActive || spatialActive || roofActive;
    internal object Report() => new
    {
        schema = 1, mod = ModId, version, mvid = assembly.ManifestModule.ModuleVersionId, fingerprint, admitted, identityReviewed, admissionMode,
        states = new Dictionary<string, string>(states), capActive, spatialActive, roofActive, dispatchActive,
        dispatch = dispatch.Values.Select(d => new { method = d.Target.Name, refused = d.Refused, installed = applied.GetValueOrDefault(d.Target) }).ToArray(),
        counters = new { dispatchCalls, directCalls, skippedCalls, spatialQueries, spatialCandidates, spatialNative, roofStores, roofHits, roofMisses, roofRefusals },
        methods = metrics.Select(pair => new { method = pair.Key.DeclaringType?.FullName + "." + pair.Key.Name, ilSha256 = GcoIdentity.MethodHash(pair.Key),
            foreign = Foreign(pair.Key), metrics = pair.Value.Report() }).ToArray()
    };
    internal void Stop()
    {
        stopped = true; dispatchActive = spatialActive = false;
        bool roofCleared = !roofActive || ClearRoof();
        roofActive = false;
        ResetSpatial();
        helper.Events.GameLoop.OneSecondUpdateTicked -= OnSecond;
        helper.Events.GameLoop.DayStarted -= OnReset;
        helper.Events.GameLoop.ReturnedToTitle -= OnContentReset;
        helper.Events.Player.Warped -= OnWarp;
        helper.Events.Content.AssetsInvalidated -= OnContentReset;
        foreach (var method in installed.Distinct())
            try { if (roofCleared || method != solid) harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
        if (ReferenceEquals(active, this)) active = null;
    }
}

using HarmonyLib;
using StardewModdingAPI;
using System.Reflection;

namespace CinderboxPerformance;

// CP10: only the qualified recursive LoadPatches scope and include validation;
// CP01/02's AttemptLoad/JSON ownership is not touched.
internal sealed class CpIncludeRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP10";
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid SupportedMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpIncludeRuntime? active;
    [ThreadStatic] private static bool includeScope;
    private readonly Harmony harmony = new(Owner);
    private readonly CpIncludeOps ops = new();
    private readonly Type include, model;
    private readonly PropertyInfo[] properties;
    private readonly MethodBase[] lexicalGuards, validationGuards;
    private readonly MethodInfo load, split, validate;
    private bool lexicalInstalled, validationInstalled;
    private string lexicalReason = "not installed", validationReason = "not installed";
    private long scopes, refusedScopes, failures;

    private CpIncludeRuntime(Type include, Type model, MethodInfo load, MethodInfo split, MethodInfo validate, MethodBase[] guards)
    {
        this.include = include; this.model = model; this.load = load; this.split = split; this.validate = validate;
        lexicalGuards = guards;
        const BindingFlags all = BindingFlags.DeclaredOnly | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static;
        validationGuards = include.GetNestedTypes(BindingFlags.Public | BindingFlags.NonPublic)
            .Where(t => t.Name.StartsWith("<GetInvalidFields>", StringComparison.Ordinal))
            .SelectMany(t => t.GetMethods(all).Cast<MethodBase>().Concat(t.GetConstructors(all)))
            .Append(validate).Distinct().ToArray();
        properties = model.GetProperties().Where(p => p.Name != "Changes").ToArray();
        if (properties.Length != 5 || properties.Any(p => p.GetMethod == null || p.GetIndexParameters().Length != 0))
            throw new InvalidOperationException("ContentConfig property shape changed");
    }
    internal static CpIncludeRuntime? Install(IModHelper helper, IMonitor monitor, bool enabled, out string reason)
    {
        reason = "disabled";
        if (!enabled) return null;
        if (active != null) { reason = "already installed"; return null; }
        CpIncludeRuntime? adapter = null;
        try
        {
            var assembly = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1" ||
                assembly?.ManifestModule.ModuleVersionId != SupportedMvid ||
                assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != SupportedBuild)
            { reason = "unqualified Content Patcher build"; return null; }

            Type Need(string name) => assembly.GetType("ContentPatcher.Framework." + name, true)!;
            var model = Need("ConfigModels.ContentConfig");
            var include = Need("Patches.IncludePatch");
            var patch = Need("Patches.Patch");
            var iPatch = Need("Patches.IPatch");
            var lexer = Need("Lexing.Lexer");
            var loader = Need("PatchLoader");
            var load = loader.GetMethods(BindingFlags.Public | BindingFlags.Instance).Single(m => m.Name == "LoadPatches");
            var args = load.GetParameters();
            var split = lexer.GetMethod("SplitLexically", [typeof(string), typeof(string), typeof(bool), typeof(bool)])!;
            var validate = include.GetMethod("GetInvalidFields", BindingFlags.Instance | BindingFlags.NonPublic, null, [model], null)!;
            if (args.Length != 6 || args[0].ParameterType != Need("RawContentPack") ||
                args[1].ParameterType != Need("ConfigModels.PatchConfig").MakeArrayType() ||
                args[3].ParameterType != typeof(int[]) || args[5].ParameterType != patch ||
                load.ReturnType != typeof(IEnumerable<>).MakeGenericType(iPatch) ||
                split.ReturnType != typeof(IEnumerable<string>) || validate.ReturnType != typeof(IEnumerable<string>) ||
                load.IsGenericMethod || split.IsGenericMethod || validate.IsGenericMethod || split.IsStatic || validate.IsStatic)
            { reason = "unsupported CP10 signatures"; return null; }

            // Include generated iterator bodies and lexical token methods: a foreign
            // patch inside the lexer can change results even if SplitLexically is untouched.
            const BindingFlags all = BindingFlags.DeclaredOnly | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static;
            var lexicalTypes = assembly.GetTypes().Where(t => t.Namespace?.StartsWith("ContentPatcher.Framework.Lexing", StringComparison.Ordinal) == true).ToArray();
            var guards = lexicalTypes.SelectMany(t => t.GetMethods(all).Cast<MethodBase>().Concat(t.GetConstructors(all)))
                .Append(load).Distinct().ToArray();
            adapter = new(include, model, load, split, validate, guards);
            active = adapter;
            adapter.InstallTargets();
            reason = adapter.lexicalReason + "; " + adapter.validationReason;
            return adapter;
        }
        catch (Exception ex)
        {
            adapter?.Stop();
            reason = "CP10 unavailable: " + ex.GetType().Name;
            monitor.Log(reason, LogLevel.Warn);
            return null;
        }
    }

    private static bool Foreign(MethodBase method) => CpHookOwnership.HasForeign(method, Owner);
    private static HarmonyMethod Hook(string name) => new(typeof(CpIncludeRuntime), name);
    private void InstallTargets()
    {
        if (lexicalGuards.Any(Foreign)) lexicalReason = "lexical: foreign owner";
        else try
        {
            harmony.Patch(load, prefix: Hook(nameof(LoadPrefix)), finalizer: Hook(nameof(LoadFinalizer)));
            harmony.Patch(split, prefix: Hook(nameof(SplitPrefix)), postfix: Hook(nameof(SplitPostfix)));
            lexicalInstalled = true; lexicalReason = "lexical: installed";
        }
        catch (Exception ex)
        {
            Unpatch(load); Unpatch(split); lexicalReason = "lexical refused: " + ex.GetType().Name;
        }
        if (validationGuards.Any(Foreign)) validationReason = "validation: foreign owner";
        else try
        {
            harmony.Patch(validate, prefix: Hook(nameof(ValidatePrefix)));
            validationInstalled = true; validationReason = "validation: installed";
        }
        catch (Exception ex)
        { Unpatch(validate); validationReason = "validation refused: " + ex.GetType().Name; }
    }

    private static void LoadPrefix(object? __5, out bool? __state)
    {
        __state = includeScope;
        includeScope = false;
        var r = active;
        if (r == null || !r.lexicalInstalled || __5?.GetType() != r.include) return;
        try
        {
            if (r.lexicalGuards.Any(Foreign)) { Interlocked.Increment(ref r.refusedScopes); return; }
            includeScope = true;
            Interlocked.Increment(ref r.scopes);
        }
        catch { Interlocked.Increment(ref r.failures); }
    }
    private static Exception? LoadFinalizer(Exception? __exception, bool? __state)
    { if (__state.HasValue) includeScope = __state.Value; return __exception; }

    private static bool SplitPrefix(string? __0, string __1, bool __2, bool __3, ref IEnumerable<string> __result, out string? __state)
    {
        __state = null;
        var r = active;
        if (r == null || !r.lexicalInstalled || !includeScope || __0 == null || __1 != "," || !__2 || !__3) return true;
        try
        {
            if (CpIncludeOps.IsLiteral(__0)) { __result = r.ops.Literal(__0); return false; }
            if (r.ops.TryGet(__0, out var result)) { __result = result!; return false; }
            __state = __0;
        }
        catch { Interlocked.Increment(ref r.failures); }
        return true;
    }
    private static void SplitPostfix(ref IEnumerable<string> __result, string? __state)
    {
        var r = active;
        if (r != null && r.lexicalInstalled && __state != null && __result != null)
            __result = r.ops.Capture(__state, __result);
    }

    private static bool ValidatePrefix(object __0, ref IEnumerable<string> __result)
    {
        var r = active;
        if (r == null || !r.validationInstalled || __0?.GetType() != r.model || r.validationGuards.Any(Foreign)) return true;
        __result = r.ops.InvalidFields(__0, r.properties);
        return false;
    }

    internal bool IsActive => lexicalInstalled && validationInstalled && !lexicalGuards.Any(Foreign) && !validationGuards.Any(Foreign);
    internal bool AnyActive => (lexicalInstalled && !lexicalGuards.Any(Foreign)) || (validationInstalled && !validationGuards.Any(Foreign));
    internal object Report(bool inspectOwnership = true) => new
    {
        active = inspectOwnership ? IsActive : lexicalInstalled && validationInstalled, lexical = lexicalInstalled && (!inspectOwnership || !lexicalGuards.Any(Foreign)), validation = validationInstalled && (!inspectOwnership || !validationGuards.Any(Foreign)),
        lexicalReason, validationReason, scopes, refusedScopes, failures, counters = ops.Report(),
        ownership = inspectOwnership ? CpHookOwnership.Describe(new MethodBase[] { load, split, validate }, Owner) : null,
        lexicalForeignOwners = inspectOwnership ? CpHookOwnership.Summary(lexicalGuards, Owner) : null,
        validationForeignOwners = inspectOwnership ? CpHookOwnership.Summary(validationGuards, Owner) : null
    };
    private void Unpatch(MethodBase method)
    { try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        lexicalInstalled = validationInstalled = false;
        if (active == this) active = null;
        ops.Stop();
        Unpatch(load); Unpatch(split); Unpatch(validate);
    }
}

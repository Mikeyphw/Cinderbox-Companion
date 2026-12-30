using HarmonyLib;
using StardewModdingAPI;
using System.Reflection;
using System.Diagnostics;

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
    private bool lexicalInstalled, validationInstalled, structureInstalled;
    private CpIncludeStructure? structure;
    private MethodInfo? parseBits;
    private string structureReason = "disabled", constructionReason = "disabled";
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
    internal static CpIncludeRuntime? Install(IModHelper helper, IMonitor monitor, bool enabled, bool structural, bool optimizeConstruction, out string reason)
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
            if (structural) adapter.InstallStructure(lexer, Need);
            if (optimizeConstruction && adapter.lexicalInstalled)
            {
                try { adapter.harmony.Patch(load, transpiler: Hook(nameof(ConstructionTranspiler))); }
                catch (Exception ex) { adapter.constructionReason = "refused: " + ex.GetType().Name; }
            }
            reason = adapter.lexicalReason + "; " + adapter.validationReason + "; structure: " + adapter.structureReason;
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

    private static IEnumerable<CodeInstruction> ConstructionTranspiler(IEnumerable<CodeInstruction> instructions)
    {
        var original = instructions.ToList();
        var r = active;
        if (r == null) return original;
        try
        {
            var candidate = original.Select(c => new CodeInstruction(c)).ToList();
            if (Foreign(r.load) || !CpEvaluationTransforms.PatchIndex(candidate))
            { r.constructionReason = "IL or ownership mismatch"; return original; }
            r.constructionReason = "installed: fresh index paths";
            return candidate;
        }
        catch { r.constructionReason = "refused"; return original; }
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

    private void InstallStructure(Type lexer, Func<string, Type> need)
    {
        if (!lexicalInstalled) { structureReason = "requires qualified CP10 lexical scope"; return; }
        try
        {
            var iface = need("Lexing.LexTokens.ILexToken");
            var method = lexer.GetMethod("ParseBits", [typeof(string), typeof(bool), typeof(bool)]);
            if (method == null || method.IsStatic || method.IsGenericMethod ||
                method.ReturnType != typeof(IEnumerable<>).MakeGenericType(iface) || lexicalGuards.Any(Foreign))
                throw new InvalidOperationException("unqualified ParseBits");
            structure = new(iface, need("Lexing.LexTokens.LexTokenLiteral"),
                need("Lexing.LexTokens.LexTokenToken"), need("Lexing.LexTokens.LexTokenInput"));
            object instance = lexer.GetProperty("Instance", BindingFlags.Static | BindingFlags.Public)?.GetValue(null)
                ?? throw new InvalidOperationException("lexer instance");
            // Real original-lexer probes, no game context or content-pack state.
            foreach (var (raw, implied, trim) in new[] {
                ("Data/Test", false, false), ("  spaced  ", false, true), ("  ", false, true),
                ("Season", true, false), ("  HasMod  ", true, true), ("", false, false),
                ("{{Season}}", false, false), ("prefix {{Random: a, {{Season}}}} suffix", false, true),
                ("HasMod: Example.Mod", true, false), ("{{Random|key=value}}", false, false),
                ("{{Random:}}", false, false), ("x:y|z", false, false)
            })
            {
                object original = method.Invoke(instance, [raw, implied, trim])!;
                if (!structure.CheckOriginal(raw, implied, trim, original))
                    throw new InvalidOperationException("lexical probe mismatch");
            }
            parseBits = method;
            harmony.Patch(method, prefix: Hook(nameof(StructurePrefix)), postfix: Hook(nameof(StructurePostfix)));
            structureInstalled = true; structureReason = "installed; compiled delegates; actual lexer probes passed";
        }
        catch (Exception ex)
        {
            if (parseBits != null) Unpatch(parseBits);
            structure?.Stop(); structure = null;
            structureReason = "refused: " + ex.GetType().Name;
        }
    }

    // The target is NON-generic; Harmony supplies the interface result as object.
    private static bool StructurePrefix(string? __0, bool __1, bool __2, ref object __result, out long __state)
    {
        __state = 0;
        var r = active;
        if (r == null || !includeScope || !r.structureInstalled || r.structure == null || __0 == null) return true;
        if (r.structure.TryReplay(__0, __1, __2, out var result))
        {
            __result = result!;
            return false;
        }
        __state = Stopwatch.GetTimestamp();
        return true;
    }
    private static void StructurePostfix(string? __0, bool __1, bool __2, object __result, long __state)
    {
        var r = active;
        if (__state != 0 && r?.structureInstalled == true && __0 != null && __result != null)
        {
            r.structure?.ObserveOriginal(__state);
            r.structure?.Capture(__0, __1, __2, __result);
        }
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
    internal bool StructureActive => structureInstalled && lexicalInstalled && !lexicalGuards.Any(Foreign);
    internal bool AnyActive => (lexicalInstalled && !lexicalGuards.Any(Foreign)) || (validationInstalled && !validationGuards.Any(Foreign));
    internal object Report(bool inspectOwnership = true) => new
    {
        active = inspectOwnership ? IsActive : lexicalInstalled && validationInstalled, lexical = lexicalInstalled && (!inspectOwnership || !lexicalGuards.Any(Foreign)), validation = validationInstalled && (!inspectOwnership || !validationGuards.Any(Foreign)),
        lexicalReason, validationReason, scopes, refusedScopes, failures, counters = ops.Report(),
        structure = inspectOwnership ? StructureActive : structureInstalled, structureReason, structureMetrics = structure?.Report(), constructionReason,
        ownership = inspectOwnership ? CpHookOwnership.Describe(new MethodBase[] { load, split, validate }, Owner) : null,
        lexicalForeignOwners = inspectOwnership ? CpHookOwnership.Summary(lexicalGuards, Owner) : null,
        validationForeignOwners = inspectOwnership ? CpHookOwnership.Summary(validationGuards, Owner) : null
    };
    private void Unpatch(MethodBase method)
    { try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        lexicalInstalled = validationInstalled = structureInstalled = false;
        if (active == this) active = null;
        ops.Stop();
        structure?.Stop();
        if (parseBits != null) Unpatch(parseBits);
        Unpatch(load); Unpatch(split); Unpatch(validate);
    }
}

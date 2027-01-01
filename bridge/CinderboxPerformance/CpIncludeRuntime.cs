using HarmonyLib;
using StardewModdingAPI;
using System.Reflection;
using System.Diagnostics;
using System.Linq.Expressions;
using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// CP10: only the qualified recursive LoadPatches scope and include validation;
// CP01/02's AttemptLoad/JSON ownership is not touched.
internal sealed class CpIncludeRuntime
{
    private ScoFlatIncludeRuntime? flat;
    private ScoPartRuntime? partRuntime;
    private ScoGraphRuntime? graphRuntime;
    [ThreadStatic] private static bool graphScope, validationScope;
    internal static bool GraphConstructionScope => graphScope;
    [ThreadStatic] private static bool partScope;
    internal static bool PartConstructionScope => partScope;
    private static ScoFlatIncludeRuntime? flatFallback;
    private string flatReason = "disabled", literalPlanReason = "disabled";
    private MethodInfo? literalParser, actionParser, rateParser, tokenUses;
    private Type? conditionEnum;
    private string enumNameReason = "disabled";
    private Type? actionEnum, rateEnum;
    private MethodBase[] enumGuards = [];
    private string enumReason = "disabled";
    [ThreadStatic] private static bool enumScope;
    private MethodBase[] literalGuards = [];
    private Func<object, bool>? noMigrations;
    private Func<string, object, object>? makeLiteralPlan;
    private long literalPlanHits, literalPlanBypasses;
    private static readonly char[] LiteralSpecial = ['{', '}', ':', '|'];
    [ThreadStatic] private static bool flatScope, literalPlanScope;
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP10";
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid SupportedMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpIncludeRuntime? active;
    [ThreadStatic] private static bool includeScope;
    private readonly Harmony harmony = new(Owner);
    private readonly CpIncludeOps ops = new();
    private readonly ScoPathCache paths = new();
    private Func<object, string?, string, bool, bool, IEnumerable<string>>? nativeSplit;
    private static Func<object, string?, string, bool, bool, IEnumerable<string>>? pathFallback;
    private MethodInfo? splitIterator, rawTokenText, placeholders, conditionOrder;
    private string conditionOrderReason = "disabled", lexicalArrayReason = "disabled";
    private readonly List<MethodInfo> lexicalArrayTargets = new();
    private static Func<object, string?, bool, bool, object>? lexicalArrayFallback;
    [ThreadStatic] private static bool fusedLexRead;
    private Func<object?, bool, Func<object, Array?>, object>? enumeratePlaceholders;
    private Func<object, Array?>? tokenChildren;
    private Func<object, object?>[]? validationGetters;
    private MethodBase[] expressionGuards = [];
    private string pathReason = "disabled", expressionReason = "disabled";
    private long expressionRefusals;
    [ThreadStatic] private static bool expressionScope, fusedPathRead;
    [ThreadStatic] private static bool constantsScope, hasModScope, pathScope;
    internal static bool StaticConstantsScope => constantsScope;
    internal static bool StaticHasModScope => hasModScope;
    private readonly Type include, model;
    private readonly PropertyInfo[] properties;
    private readonly MethodBase[] lexicalGuards, validationGuards;
    private readonly MethodInfo load, split, validate;
    private bool lexicalInstalled, validationInstalled, structureInstalled;
    private CpIncludeStructure? structure;
    private MethodInfo? parseBits;
    private string structureReason = "disabled", constructionReason = "disabled";
    private string lexicalReason = "not installed", validationReason = "not installed";
    private long scopes, refusedScopes, failures, scopeGuardTicks;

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
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns optimization"; return null; }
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
                adapter.flat = ScoFlatIncludeRuntime.Create(loader, Need("ConfigModels.PatchConfig"),
                    Path.Combine(helper.DirectoryPath, "cache", "sco-flat-include-v1"), SupportedBuild + "|" + SupportedMvid);
                if (adapter.flat != null) flatFallback = adapter.flat;
                else adapter.flatReason = "unqualified native preparation";
                try { adapter.harmony.Patch(load, transpiler: Hook(nameof(ConstructionTranspiler))); }
                catch (Exception ex) { adapter.constructionReason = "refused: " + ex.GetType().Name; }
                adapter.InstallPathSplits(loader);
                adapter.InstallExpressionTraversal(Need);
                adapter.InstallValidationGetters();
                adapter.InstallConditionOrder(loader);
                adapter.InstallLexicalArrays(loader, Need);
                adapter.InstallLiteralPlan(Need);
                adapter.InstallEnumPlans(loader, Need);
                adapter.InstallEnumNames(Need);
                adapter.partRuntime = ScoPartRuntime.Install(Need);
                adapter.graphRuntime = ScoGraphRuntime.Install(Need);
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
            if (Foreign(r.load))
            { r.constructionReason = "foreign owner"; r.flatReason = "foreign owner"; return original; }
            bool index = CpEvaluationTransforms.PatchIndex(candidate);
            r.constructionReason = index ? "installed: fresh index paths" : "IL mismatch";
            if (r.flat != null)
            {
                var prepare = typeof(CpIncludeRuntime).GetMethod(nameof(PrepareFlat), BindingFlags.NonPublic | BindingFlags.Static)!;
                var complete = typeof(CpIncludeRuntime).GetMethod(nameof(CompleteFlat), BindingFlags.NonPublic | BindingFlags.Static)!;
                bool ok = CpEvaluationTransforms.PatchFlatPreparation(candidate, r.flat.Split, r.flat.Name, r.flat.PatchType, prepare, complete);
                r.flatReason = ok ? "installed: flattened native split/name preparation" : "IL mismatch";
            }
            return candidate;
        }
        catch { r.constructionReason = "refused"; return original; }
    }

    private static T[] PrepareFlat<T>(object loader, IEnumerable<T> raw) where T : class =>
        flatFallback!.Prepare(loader, raw, flatScope);
    private static void CompleteFlat<T>(object loader, T[] rows) where T : class =>
        flatFallback!.Complete(loader, rows);

    // CP's current-format AggregateMigration has no migration entries.
    // For an exact token-free literal its parser only creates a LiteralString
    // with the current occurrence breadcrumb. Compile that constructor path,
    // never a managed token object or an evaluated dynamic value.
    private void InstallLiteralPlan(Func<string, Type> need)
    {
        try
        {
            var parser = need("TokenParser");
            var literal = need("Conditions.LiteralString");
            var path = need("LogPathBuilder");
            var managed = need("IManagedTokenString");
            var migration = need("Migrations.AggregateMigration");
            var migrations = migration.GetField("Migrations", BindingFlags.Instance | BindingFlags.NonPublic)!;
            var migrator = parser.GetProperty("Migrator")!;
            literalParser = parser.GetMethods(BindingFlags.Public | BindingFlags.Instance).Single(m => m.Name == "TryParseString");
            var args = literalParser.GetParameters();
            var ctor = literal.GetConstructor([typeof(string), path]);
            if (ctor == null || literalParser.ReturnType != typeof(bool) || args.Length != 6 ||
                args[0].ParameterType != typeof(string) || args[2].ParameterType != path ||
                args[3].ParameterType != typeof(string).MakeByRefType() ||
                args[4].ParameterType != managed.MakeByRefType() || !managed.IsAssignableFrom(literal) ||
                !migrations.IsInitOnly || !migrations.FieldType.IsArray || migrator.GetMethod == null ||
                !RuntimeFeature.IsDynamicCodeCompiled)
            { literalPlanReason = "unqualified literal construction"; return; }
            literalGuards = [literalParser, ctor, migrator.GetMethod!, path.GetMethod("ToString", Type.EmptyTypes)!,
                .. parser.GetMethods(BindingFlags.Instance | BindingFlags.Public).Where(m => m.Name is "CreateTokenString" or "CreateTokenStringOrNull"),
                .. migration.GetMethods(BindingFlags.Instance | BindingFlags.Public).Where(m => m.Name == "TryMigrate"),
                .. literal.GetMethods(BindingFlags.Instance | BindingFlags.Public | BindingFlags.DeclaredOnly),
                .. need("Lexing.LexTokens.LexTokenLiteral").GetConstructors()];
            if (literalGuards.Any(Foreign)) { literalPlanReason = "foreign literal construction owner"; return; }
            var self = Expression.Parameter(typeof(object));
            var m = Expression.Variable(migrator.PropertyType);
            noMigrations = Expression.Lambda<Func<object, bool>>(Expression.Block([m],
                Expression.Assign(m, Expression.Property(Expression.Convert(self, parser), migrator)),
                Expression.AndAlso(Expression.TypeEqual(m, migration),
                    Expression.Equal(Expression.ArrayLength(Expression.Field(Expression.Convert(m, migration), migrations)), Expression.Constant(0)))), self).Compile();
            var raw = Expression.Parameter(typeof(string));
            var breadcrumb = Expression.Parameter(typeof(object));
            makeLiteralPlan = Expression.Lambda<Func<string, object, object>>(
                Expression.Convert(Expression.New(ctor, raw, Expression.Convert(breadcrumb, path)), typeof(object)), raw, breadcrumb).Compile();
            harmony.Patch(literalParser, transpiler: Hook(nameof(LiteralPlanTranspiler)));
        }
        catch (Exception ex) { literalPlanReason = "refused: " + ex.GetType().Name; }
    }
    private static IEnumerable<CodeInstruction> LiteralPlanTranspiler(IEnumerable<CodeInstruction> instructions,
        System.Reflection.Emit.ILGenerator generator, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.literalParser == null || Foreign(__originalMethod)) return original;
        try
        {
            var candidate = original.Select(c => new CodeInstruction(c)).ToList();
            var managed = r.literalParser.GetParameters()[4].ParameterType.GetElementType()!;
            var helper = typeof(CpIncludeRuntime).GetMethod(nameof(TryLiteralPlan), BindingFlags.Static | BindingFlags.NonPublic)!;
            if (!CpEvaluationTransforms.PatchLiteralPlan(candidate, generator, helper, managed))
            { r.literalPlanReason = "IL mismatch"; return original; }
            r.literalPlanReason = "installed: current-format literal construction";
            return candidate;
        }
        catch { r.literalPlanReason = "refused"; return original; }
    }
    private static bool TryLiteralPlan<T>(object parser, string? raw, object path, ref string? error, ref T? parsed) where T : class
    {
        var r = active;
        if (r == null || !literalPlanScope || r.noMigrations == null || r.makeLiteralPlan == null) return false;
        try
        {
            if (path == null || (raw != null && (raw.Length > 4096 || raw.IndexOfAny(LiteralSpecial) >= 0)) || !r.noMigrations(parser))
            { Interlocked.Increment(ref r.literalPlanBypasses); return false; }
            string text = string.IsNullOrWhiteSpace(raw) ? string.Empty : raw;
            var value = (T)r.makeLiteralPlan(text, path);
            error = null; parsed = value;
            Interlocked.Increment(ref r.literalPlanHits); return true;
        }
        catch { Interlocked.Increment(ref r.literalPlanBypasses); return false; }
    }

    private void InstallEnumPlans(Type loader, Func<string, Type> need)
    {
        try
        {
            actionEnum = need("Conditions.PatchType");
            actionParser = loader.GetMethods(BindingFlags.Instance | BindingFlags.NonPublic).Single(m => m.Name == "LoadPatch");
            rateParser = loader.GetMethods(BindingFlags.Instance | BindingFlags.Public).Single(m => m.Name == "TryParseUpdateRate");
            var args = rateParser.GetParameters();
            rateEnum = args.Length == 3 ? args[1].ParameterType.GetElementType() : null;
            if (rateEnum == null || !actionEnum.IsEnum || !rateEnum.IsEnum || Enum.GetUnderlyingType(rateEnum) != typeof(int) ||
                rateParser.ReturnType != typeof(bool) || args[0].ParameterType != typeof(string) ||
                !args[1].IsOut || args[2].ParameterType != typeof(string).MakeByRefType() || !args[2].IsOut ||
                actionParser.GetParameters().Length != 9 || actionParser.GetParameters()[1].ParameterType != need("ConfigModels.PatchConfig"))
            { enumReason = "unsupported signatures"; return; }
            var parse = typeof(Enum).GetMethods(BindingFlags.Public | BindingFlags.Static)
                .Single(m => m.Name == "TryParse" && m.IsGenericMethodDefinition && m.GetParameters().Length == 3 &&
                    m.GetParameters()[0].ParameterType == typeof(string) && m.GetParameters()[1].ParameterType == typeof(bool));
            enumGuards = [actionParser, rateParser, parse.MakeGenericMethod(actionEnum), parse.MakeGenericMethod(rateEnum)];
            if (enumGuards.Any(Foreign)) { enumReason = "foreign owner"; return; }
            enumReason = "installed";
            harmony.Patch(actionParser, transpiler: Hook(nameof(EnumActionTranspiler)));
            harmony.Patch(rateParser, transpiler: Hook(nameof(EnumRateTranspiler)));
        }
        catch (Exception ex) { enumReason = "refused: " + ex.GetType().Name; }
    }

    private void InstallEnumNames(Func<string, Type> need)
    {
        try
        {
            conditionEnum = need("Conditions.ConditionType");
            tokenUses = need("Conditions.TokenString").GetMethod("UsesToken", [conditionEnum]);
            if (!conditionEnum.IsEnum || tokenUses?.ReturnType != typeof(bool) || Foreign(tokenUses) ||
                Foreign(typeof(object).GetMethod(nameof(object.ToString), Type.EmptyTypes)!) ||
                Foreign(typeof(Enum).GetMethod(nameof(object.ToString), Type.EmptyTypes)!))
            { enumNameReason = "unsupported or foreign owner"; return; }
            harmony.Patch(tokenUses, transpiler: Hook(nameof(EnumNameTranspiler)));
        }
        catch (Exception ex) { enumNameReason = "refused: " + ex.GetType().Name; }
    }

    private static IEnumerable<CodeInstruction> EnumNameTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.conditionEnum == null || Foreign(__originalMethod)) return original;
        var candidate = original.Select(i => new CodeInstruction(i)).ToList();
        if (!CpEvaluationTransforms.PatchEnumName(candidate, r.conditionEnum,
            typeof(ScoEnumPlan).GetMethod(nameof(ScoEnumPlan.Name), BindingFlags.Static | BindingFlags.NonPublic)!))
        { r.enumNameReason = "IL mismatch"; return original; }
        r.enumNameReason = "installed";
        return candidate;
    }

    private static IEnumerable<CodeInstruction> EnumActionTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.actionEnum == null || Foreign(__originalMethod)) return original;
        var candidate = original.Select(c => new CodeInstruction(c)).ToList();
        if (!CpEvaluationTransforms.PatchActionEnum(candidate, r.actionEnum, typeof(CpIncludeRuntime).GetMethod(nameof(ParseAction), BindingFlags.Static | BindingFlags.NonPublic)!))
        { r.enumReason = "action IL mismatch"; return original; }
        return candidate;
    }
    private static IEnumerable<CodeInstruction> EnumRateTranspiler(IEnumerable<CodeInstruction> instructions, System.Reflection.Emit.ILGenerator generator, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.rateEnum == null || Foreign(__originalMethod)) return original;
        var candidate = original.Select(c => new CodeInstruction(c)).ToList();
        if (!CpEvaluationTransforms.PatchRateEnum(candidate, generator, r.rateEnum, typeof(CpIncludeRuntime).GetMethod(nameof(ParseRate), BindingFlags.Static | BindingFlags.NonPublic)!))
        { r.enumReason = "rate IL mismatch"; return original; }
        return candidate;
    }
    private static bool ParseAction<T>(string? source, bool ignoreCase, out T value) where T : struct, Enum
        => ScoEnumPlan.Action(source, ignoreCase, out value, enumScope);
    private static bool ParseRate<T>(string? source, ref T value, ref string? error) where T : struct, Enum
    {
        try { return ScoEnumPlan.Rate(source, ref value, ref error, enumScope); }
        catch { return false; }
    }

    private void InstallLexicalArrays(Type loader, Func<string, Type> need)
    {
        if (!structureInstalled || parseBits == null) return;
        try
        {
            var self = Expression.Parameter(typeof(object));
            var raw = Expression.Parameter(typeof(string));
            var implied = Expression.Parameter(typeof(bool));
            var trim = Expression.Parameter(typeof(bool));
            lexicalArrayFallback = Expression.Lambda<Func<object, string?, bool, bool, object>>(
                Expression.Convert(Expression.Call(Expression.Convert(self, parseBits.DeclaringType!), parseBits, raw, implied, trim), typeof(object)),
                self, raw, implied, trim).Compile();
            var parser = need("TokenParser");
            var targets = new[] {
                loader.GetMethods(BindingFlags.NonPublic | BindingFlags.Instance).Single(m => m.Name == "TryParseCondition"),
                parser.GetMethods(BindingFlags.Public | BindingFlags.Instance).Single(m => m.Name == "TryParseString")
            };
            foreach (var target in targets)
            {
                if (Foreign(target)) continue;
                lexicalArrayTargets.Add(target);
                harmony.Patch(target, transpiler: Hook(nameof(LexicalArrayTranspiler)));
            }
        }
        catch (Exception ex) { lexicalArrayReason = "refused: " + ex.GetType().Name; }
    }
    private static IEnumerable<CodeInstruction> LexicalArrayTranspiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.parseBits == null || Foreign(__originalMethod)) return original;
        try
        {
            var list = original.Select(c => new CodeInstruction(c)).ToList();
            var lex = r.parseBits.ReturnType.GetGenericArguments().Single();
            var helper = typeof(CpIncludeRuntime).GetMethod(nameof(ParseLexicalArray), BindingFlags.NonPublic | BindingFlags.Static)!;
            if (!CpEvaluationTransforms.PatchLexicalArray(list, r.parseBits, lex, helper)) return original;
            r.lexicalArrayReason = "installed: direct fresh lexical arrays";
            return list;
        }
        catch { return original; }
    }
    private static T[] ParseLexicalArray<T>(object lexer, string? raw, bool implied, bool trim)
    {
        var r = active;
        if (r?.structureInstalled == true && includeScope && r.structure != null &&
            r.structure.TryReplay(raw, implied, trim, out var materialized, directArray: true))
            return (T[])materialized!;
        bool previous = fusedLexRead; fusedLexRead = true;
        try { return ((IEnumerable<T>)lexicalArrayFallback!(lexer, raw, implied, trim)).ToArray(); }
        finally { fusedLexRead = previous; }
    }

    private void InstallConditionOrder(Type loader)
    {
        try
        {
            conditionOrder = loader.GetMethods(BindingFlags.Public | BindingFlags.Instance)
                .Single(m => m.Name == "TryParseConditions");
            if (conditionOrder.ReturnType != typeof(bool) || Foreign(conditionOrder))
            { conditionOrderReason = "foreign or unsupported native condition parser"; return; }
            harmony.Patch(conditionOrder, transpiler: Hook(nameof(ConditionOrderTranspiler)));
        }
        catch (Exception ex)
        { conditionOrderReason = "refused: " + ex.GetType().Name; if (conditionOrder != null) Unpatch(conditionOrder); }
    }
    private static IEnumerable<CodeInstruction> ConditionOrderTranspiler(IEnumerable<CodeInstruction> instructions)
    {
        var original = instructions.ToList();
        var r = active;
        if (r?.conditionOrder == null) return original;
        try
        {
            var candidate = original.Select(c => new CodeInstruction(c)).ToList();
            var helper = typeof(CpIncludeRuntime).GetMethod(nameof(OrderConditions), BindingFlags.NonPublic | BindingFlags.Static)!;
            if (Foreign(r.conditionOrder) || !CpEvaluationTransforms.PatchConditionOrder(candidate, helper))
            { r.conditionOrderReason = "IL or ownership mismatch"; return original; }
            r.conditionOrderReason = "installed: stable condition preparation plans"; return candidate;
        }
        catch { r.conditionOrderReason = "refused"; return original; }
    }
    private static IOrderedEnumerable<KeyValuePair<string, string?>> OrderConditions(
        IEnumerable<KeyValuePair<string, string?>> input, Func<KeyValuePair<string, string?>, int> selector)
        => ScoConstructionPlans.Order(input, selector, includeScope);

    private void InstallPathSplits(Type loader)
    {
        try
        {
            var native = loader.GetMethod("SplitPatches", BindingFlags.NonPublic | BindingFlags.Instance)
                ?? throw new InvalidOperationException("missing SplitPatches");
            var iterator = native.GetCustomAttribute<IteratorStateMachineAttribute>()?.StateMachineType
                ?? throw new InvalidOperationException("missing split iterator");
            splitIterator = iterator.GetMethod("MoveNext", BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Instance)
                ?? throw new InvalidOperationException("missing MoveNext");
            if (splitIterator.ReturnType != typeof(bool) || Foreign(native) || Foreign(splitIterator))
            { pathReason = "foreign or unsupported split iterator"; return; }
            if (!RuntimeFeature.IsDynamicCodeCompiled) { pathReason = "compiled delegate unavailable"; return; }
            var self = Expression.Parameter(typeof(object));
            var raw = Expression.Parameter(typeof(string));
            var delim = Expression.Parameter(typeof(string));
            var ignore = Expression.Parameter(typeof(bool));
            var trim = Expression.Parameter(typeof(bool));
            nativeSplit = Expression.Lambda<Func<object, string?, string, bool, bool, IEnumerable<string>>>(
                Expression.Call(Expression.Convert(self, split.DeclaringType!), split, raw, delim, ignore, trim),
                self, raw, delim, ignore, trim).Compile();
            pathFallback = nativeSplit;
            harmony.Patch(splitIterator, transpiler: Hook(nameof(PathTranspiler)));
        }
        catch (Exception ex) { pathReason = "refused: " + ex.GetType().Name; if (splitIterator != null) Unpatch(splitIterator); }
    }

    private static IEnumerable<CodeInstruction> PathTranspiler(IEnumerable<CodeInstruction> instructions)
    {
        var original = instructions.ToList();
        var r = active;
        if (r == null) return original;
        try
        {
            var candidate = original.Select(c => new CodeInstruction(c)).ToList();
            var helper = typeof(CpIncludeRuntime).GetMethod(nameof(NormalizePaths), BindingFlags.NonPublic | BindingFlags.Static)!;
            if (r.splitIterator == null || Foreign(r.splitIterator) ||
                !CpEvaluationTransforms.PatchPathSplits(candidate, r.split, helper))
            { r.pathReason = "IL or ownership mismatch"; return original; }
            r.pathReason = "installed: fused ordered split templates";
            return candidate;
        }
        catch { r.pathReason = "refused"; return original; }
    }

    private static string[] NormalizePaths(object lexer, string? raw, string delimiter, bool ignoreEmpty, bool trim)
    {
        // This replacement only exists in the qualified iterator. Keep the
        // compiled native delegate alive for installed detours until unpatch.
        var r = active;
        if (r?.nativeSplit == null)
            return pathFallback!(lexer, raw, delimiter, ignoreEmpty, trim).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        bool previous = fusedPathRead;
        fusedPathRead = true;
        try { return r.paths.Get(lexer, raw, delimiter, ignoreEmpty, trim, r.nativeSplit, pathScope); }
        finally { fusedPathRead = previous; }
    }

    private void InstallExpressionTraversal(Func<string, Type> need)
    {
        try
        {
            var tokenString = need("Conditions.TokenString");
            var lex = need("Lexing.LexTokens.ILexToken");
            var token = need("Lexing.LexTokens.LexTokenToken");
            var input = need("Lexing.LexTokens.LexTokenInput");
            var args = token.GetProperty("InputArgs")!;
            var parts = input.GetProperty("Parts")!;
            var hasArgs = token.GetMethod("HasInputArgs", Type.EmptyTypes)!;
            placeholders = tokenString.GetMethod("GetTokenPlaceholders", BindingFlags.Instance | BindingFlags.NonPublic,
                null, [typeof(IEnumerable<>).MakeGenericType(lex), typeof(bool)], null);
            rawTokenText = token.GetMethod("GetRawText", BindingFlags.Static | BindingFlags.NonPublic, null,
                [typeof(string), input, typeof(bool)], null);
            if (placeholders == null || rawTokenText == null || placeholders.ReturnType != typeof(IEnumerable<>).MakeGenericType(token) ||
                rawTokenText.ReturnType != typeof(string) || args.PropertyType != input || parts.PropertyType != lex.MakeArrayType() ||
                hasArgs.ReturnType != typeof(bool) || !RuntimeFeature.IsDynamicCodeCompiled)
                throw new InvalidOperationException("unqualified expression traversal");
            var iterator = placeholders.GetCustomAttribute<IteratorStateMachineAttribute>()?.StateMachineType
                ?? throw new InvalidOperationException("missing native placeholder iterator");
            expressionGuards = new MethodBase[] { placeholders, rawTokenText, args.GetMethod!, parts.GetMethod!, hasArgs }
                .Concat(iterator.GetMethods(BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.DeclaredOnly)).ToArray();
            if (expressionGuards.Any(Foreign)) { expressionReason = "foreign expression owner"; return; }
            var self = Expression.Parameter(typeof(object));
            var a = Expression.Variable(input);
            tokenChildren = Expression.Lambda<Func<object, Array?>>(Expression.Block([a],
                Expression.Assign(a, Expression.Property(Expression.Convert(self, token), args)),
                Expression.Condition(Expression.Equal(a, Expression.Constant(null, input)),
                    Expression.Constant(null, typeof(Array)), Expression.Convert(Expression.Property(a, parts), typeof(Array)))), self).Compile();
            enumeratePlaceholders = typeof(ScoNativeOps).GetMethod(nameof(ScoNativeOps.Placeholders), BindingFlags.NonPublic | BindingFlags.Static)!
                .MakeGenericMethod(lex, token).CreateDelegate<Func<object?, bool, Func<object, Array?>, object>>();
            harmony.Patch(placeholders, prefix: Hook(nameof(PlaceholderPrefix)));
            harmony.Patch(rawTokenText, prefix: Hook(nameof(RawTokenPrefix)));
            expressionReason = "installed: fresh lexical traversal and constant token text";
        }
        catch (Exception ex)
        {
            if (placeholders != null) Unpatch(placeholders);
            if (rawTokenText != null) Unpatch(rawTokenText);
            expressionReason = "refused: " + ex.GetType().Name;
        }
    }

    private static bool PlaceholderPrefix(object? __0, bool __1, ref object __result)
    {
        var r = active;
        if (r == null || !expressionScope || r.enumeratePlaceholders == null || r.tokenChildren == null) return true;
        __result = r.enumeratePlaceholders(__0, __1, r.tokenChildren);
        return false;
    }

    private static bool RawTokenPrefix(string? __0, object? __1, bool __2, ref string __result)
    {
        if (!expressionScope || __1 != null) return true;
        __result = ScoNativeOps.RawTokenName(__0, __2);
        return false;
    }

    private void InstallValidationGetters()
    {
        if (!validationInstalled || !RuntimeFeature.IsDynamicCodeCompiled) return;
        try
        {
            validationGetters = properties.Select(p =>
            {
                var obj = Expression.Parameter(typeof(object));
                return Expression.Lambda<Func<object, object?>>(Expression.Convert(
                    Expression.Property(Expression.Convert(obj, model), p), typeof(object)), obj).Compile();
            }).ToArray();
        }
        catch { validationGetters = null; }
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
        if (!fusedLexRead && r.structure.TryReplay(__0, __1, __2, out var result))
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
            long elapsed = Stopwatch.GetTimestamp() - __state;
            r.structure?.ObserveOriginal(__state);
            r.structure?.Capture(__0, __1, __2, __result, elapsed);
        }
    }

    private static void LoadPrefix(object? __5, out (bool Include, bool Expression, bool Constants, bool HasMod, bool Path, bool Flat, bool Literal, bool Enum, bool Part, bool Graph, bool Validation)? __state)
    {
        __state = (includeScope, expressionScope, constantsScope, hasModScope, pathScope, flatScope, literalPlanScope, enumScope, partScope, graphScope, validationScope);
        includeScope = expressionScope = constantsScope = hasModScope = pathScope = flatScope = literalPlanScope = enumScope = partScope = graphScope = validationScope = false;
        var r = active;
        if (r == null || !r.lexicalInstalled || __5?.GetType() != r.include) return;
        try
        {
            long guardStart = Stopwatch.GetTimestamp();
            var snapshot = new CpHookOwnership.Snapshot();
            if (snapshot.AnyForeign(r.lexicalGuards, Owner))
            { Interlocked.Increment(ref r.refusedScopes); return; }
            includeScope = true;
            if (r.expressionReason.StartsWith("installed", StringComparison.Ordinal))
            {
                expressionScope = !snapshot.AnyForeign(r.expressionGuards, Owner);
                if (!expressionScope) Interlocked.Increment(ref r.expressionRefusals);
            }
            pathScope = r.splitIterator != null && r.pathReason.StartsWith("installed", StringComparison.Ordinal) && !snapshot.HasForeign(r.splitIterator, Owner);
            (constantsScope, hasModScope) = ScoStaticRuntime.QualifyScope(snapshot);
            flatScope = r.flat != null && r.flatReason.StartsWith("installed", StringComparison.Ordinal) && r.flat.Qualify(snapshot);
            if (flatScope) r.flat!.Enter();
            literalPlanScope = r.literalPlanReason.StartsWith("installed", StringComparison.Ordinal) && !snapshot.AnyForeign(r.literalGuards, Owner);
            enumScope = r.enumReason == "installed" && !snapshot.AnyForeign(r.enumGuards, Owner);
            partScope = r.partRuntime?.Qualify(snapshot) == true;
            graphScope = r.graphRuntime?.Qualify(snapshot) == true;
            validationScope = r.validationInstalled && !snapshot.AnyForeign(r.validationGuards, Owner);
            Interlocked.Add(ref r.scopeGuardTicks, Stopwatch.GetTimestamp() - guardStart);
            Interlocked.Increment(ref r.scopes);
        }
        catch { Interlocked.Increment(ref r.failures); }
    }
    private static Exception? LoadFinalizer(Exception? __exception, (bool Include, bool Expression, bool Constants, bool HasMod, bool Path, bool Flat, bool Literal, bool Enum, bool Part, bool Graph, bool Validation)? __state)
    { try { if (flatScope) active?.flat?.Exit(__exception == null); } catch { } if (__state.HasValue) { includeScope = __state.Value.Include; expressionScope = __state.Value.Expression; constantsScope = __state.Value.Constants; hasModScope = __state.Value.HasMod; pathScope = __state.Value.Path; flatScope = __state.Value.Flat; literalPlanScope = __state.Value.Literal; enumScope = __state.Value.Enum; partScope = __state.Value.Part; graphScope = __state.Value.Graph; validationScope = __state.Value.Validation; } return __exception; }

    private static bool SplitPrefix(string? __0, string __1, bool __2, bool __3, ref IEnumerable<string> __result, out string? __state)
    {
        __state = null;
        var r = active;
        if (r == null || !r.lexicalInstalled || !includeScope || fusedPathRead || __0 == null || __1 != "," || !__2 || !__3) return true;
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
        if (r == null || !r.validationInstalled || __0?.GetType() != r.model || (includeScope ? !validationScope : r.validationGuards.Any(Foreign))) return true;
        __result = r.validationGetters == null ? r.ops.InvalidFields(__0, r.properties) : r.ops.InvalidFieldsCompiled(__0, r.properties, r.validationGetters);
        return false;
    }

    internal bool IsActive => lexicalInstalled && validationInstalled && !lexicalGuards.Any(Foreign) && !validationGuards.Any(Foreign);
    internal bool StructureActive => structureInstalled && lexicalInstalled && !lexicalGuards.Any(Foreign);
    internal bool AnyActive => (lexicalInstalled && !lexicalGuards.Any(Foreign)) || (validationInstalled && !validationGuards.Any(Foreign));
    internal object Report(bool inspectOwnership = true) => new
    {
        active = inspectOwnership ? IsActive : lexicalInstalled && validationInstalled, lexical = lexicalInstalled && (!inspectOwnership || !lexicalGuards.Any(Foreign)), validation = validationInstalled && (!inspectOwnership || !validationGuards.Any(Foreign)),
        lexicalReason, validationReason, scopes, refusedScopes, failures, scopeGuardMs = scopeGuardTicks * 1000d / Stopwatch.Frequency, counters = ops.Report(),
        structure = inspectOwnership ? StructureActive : structureInstalled, structureReason, structureMetrics = structure?.Report(), constructionReason, pathReason, pathTemplates = paths.Report(), expressionReason, expressionRefusals, expressions = ScoNativeOps.Report(), compiledValidation = validationGetters != null, conditionOrderReason, lexicalArrayReason, conditionPlans = ScoConstructionPlans.Report(), flatReason, flatIncludes = flat?.Report(), literalPlanReason, literalPlanHits, literalPlanBypasses, enumReason, enumNameReason, enumPlans = ScoEnumPlan.Report(), compiledParts = partRuntime?.Report(), graphConstruction = graphRuntime?.Report(),
        ownership = inspectOwnership ? CpHookOwnership.Describe(new MethodBase[] { load, split, validate }, Owner) : null,
        lexicalForeignOwners = inspectOwnership ? CpHookOwnership.Summary(lexicalGuards, Owner) : null,
        validationForeignOwners = inspectOwnership ? CpHookOwnership.Summary(validationGuards, Owner) : null
    };
    private void Unpatch(MethodBase method)
    { try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        lexicalInstalled = validationInstalled = structureInstalled = false;
        if (splitIterator != null) Unpatch(splitIterator);
        if (conditionOrder != null) Unpatch(conditionOrder);
        foreach (var target in lexicalArrayTargets) Unpatch(target);
        if (literalParser != null) Unpatch(literalParser);
        if (actionParser != null) Unpatch(actionParser);
        if (tokenUses != null) Unpatch(tokenUses);
        if (rateParser != null) Unpatch(rateParser);
        if (placeholders != null) Unpatch(placeholders);
        if (rawTokenText != null) Unpatch(rawTokenText);
        if (active == this) active = null;
        ops.Stop();
        structure?.Stop();
        flat?.Stop();
        partRuntime?.Stop();
        graphRuntime?.Stop();
        if (parseBits != null) Unpatch(parseBits);
        Unpatch(load); Unpatch(split); Unpatch(validate);
    }
}

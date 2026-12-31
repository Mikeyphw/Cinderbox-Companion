using System.Linq.Expressions;
using System.Reflection;
using System.Runtime.CompilerServices;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

// SCO07/08: operate only on exact audited native methods/objects. No source
// condition deletion, no alias resolution shortcuts, no mod-authorization
// changes, no cached runtime token results or game/player values.
internal sealed class ScoStaticRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO07SCO08";
    private readonly Harmony harmony = new(Owner);
    private static ScoStaticRuntime? active;
    private readonly ScoConstantSetCache sets = new();
    private MethodInfo? split, contains, contextUpdate;
    private ScoContextRuntime? contextSelection;
    [ThreadStatic] private static bool contextScope;
    private long constantLiteralEligible, constantDynamicEligible, constantNormalizedBypass, constantNormalizedEligible, constantOtherBypass, contextScopes;
    private readonly Dictionary<MethodInfo, MethodInfo[]?> normalizers = new();
    private readonly ScoConstantSetCache normalizedSets = new(512, 2L * 1024 * 1024, 4096);
    private MethodBase[] setGuards = [], hasModGuards = [];
    private Type? stringType, literalType, setType, tokenType, providerType, argumentType;
    private Func<object, bool>? ready, mutable, hasTokens;
    private Func<object, string?>? value, literalValue, name, raw;
    private Func<object, bool>? literalReady;
    private Func<object, object?>? provider, providerValues, normalize;
    private Func<object, string[]>? parsed;
    private object? nativeTrue, nativeFalse;
    private bool constantsEnabled, hasModEnabled;
    private string constantsReason = "disabled", hasModReason = "disabled";

    internal static ScoStaticRuntime? Install(IModHelper helper)
    {
        if (active != null || !RuntimeFeature.IsDynamicCodeCompiled) return null;
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().Single(a => a.GetName().Name == "ContentPatcher");
            if (helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1" ||
                cp.ManifestModule.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1") ||
                cp.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4") return null;
            var r = new ScoStaticRuntime(); active = r;
            Type Need(string name) => cp.GetType(name, true)!;
            r.InstallConstants(Need);
            r.InstallHasMod(Need);
            r.InstallContext(Need);
            r.contextSelection = ScoContextRuntime.Install(Need);
            return r;
        }
        catch { active?.Stop(); return null; }
    }

    private static HarmonyMethod Hook(string name) => new(typeof(ScoStaticRuntime), name);
    private static bool Foreign(MethodBase method) => CpHookOwnership.HasForeign(method, Owner);
    private static PropertyInfo Property(Type type, string name, Type expected, BindingFlags flags = BindingFlags.Public | BindingFlags.Instance)
    {
        var p = type.GetProperty(name, flags);
        if (p?.PropertyType != expected || p.GetMethod == null || p.GetIndexParameters().Length != 0)
            throw new InvalidOperationException("property shape: " + name);
        return p;
    }
    private static Func<object, T> Get<T>(MemberInfo member)
    {
        var o = Expression.Parameter(typeof(object));
        return Expression.Lambda<Func<object, T>>(Expression.Convert(
            Expression.MakeMemberAccess(Expression.Convert(o, member.DeclaringType!), member), typeof(T)), o).Compile();
    }

    private void InstallConstants(Func<string, Type> need)
    {
        try
        {
            stringType = need("ContentPatcher.Framework.Conditions.TokenString");
            literalType = need("ContentPatcher.Framework.Conditions.LiteralString");
            var iface = need("ContentPatcher.Framework.ITokenString");
            var invariant = need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
            setType = need("Pathoschild.Stardew.Common.Utilities.InvariantSet");
            var extensions = need("ContentPatcher.Framework.InternalExtensions");
            split = extensions.GetMethod("SplitValuesUnique", BindingFlags.Public | BindingFlags.Static,
                null, [iface, typeof(Func<string, string>)], null);
            if (split == null || split.ReturnType != invariant || !iface.IsAssignableFrom(stringType) ||
                !typeof(IReadOnlySet<string>).IsAssignableFrom(setType)) throw new InvalidOperationException("constant split shape");
            var pReady = Property(stringType, "IsReady", typeof(bool));
            var pMutable = Property(stringType, "IsMutable", typeof(bool));
            var pTokens = Property(stringType, "HasAnyTokens", typeof(bool));
            var pValue = Property(stringType, "Value", typeof(string));
            var lReady = Property(literalType, "IsReady", typeof(bool));
            var lValue = Property(literalType, "Value", typeof(string));
            var invariantSets = need("ContentPatcher.Framework.InvariantSets");
            var from = invariantSets.GetMethod("From", [typeof(IEnumerable<string>)])!;
            setGuards = [split, pReady.GetMethod!, pMutable.GetMethod!, pTokens.GetMethod!, pValue.GetMethod!, lReady.GetMethod!, lValue.GetMethod!, from,
                .. invariantSets.GetMethods(BindingFlags.Public | BindingFlags.Static).Where(m => m.Name.StartsWith("FromValue", StringComparison.Ordinal))];
            if (setGuards.Any(Foreign)) { constantsReason = "foreign constant owner"; return; }
            ready = Get<bool>(pReady); mutable = Get<bool>(pMutable); hasTokens = Get<bool>(pTokens); value = Get<string?>(pValue);
            literalReady = Get<bool>(lReady); literalValue = Get<string?>(lValue);
            harmony.Patch(split, prefix: Hook(nameof(ConstantPrefix)), postfix: Hook(nameof(ConstantPostfix)));
            constantsEnabled = true; constantsReason = "installed: native literal and live ready value sets";
        }
        catch (Exception ex) { constantsReason = "refused: " + ex.GetType().Name; if (split != null) Unpatch(split); }
    }

    private void InstallHasMod(Func<string, Type> need)
    {
        try
        {
            tokenType = need("ContentPatcher.Framework.Tokens.Token");
            providerType = need("ContentPatcher.Framework.Tokens.ValueProviders.ImmutableValueProvider");
            argumentType = need("ContentPatcher.Framework.Tokens.InputArgumentValue");
            var argIface = need("ContentPatcher.Framework.Tokens.IInputArgumentValue");
            var providerIface = need("ContentPatcher.Framework.Tokens.ValueProviders.IValueProvider");
            var invariant = need("Pathoschild.Stardew.Common.Utilities.IInvariantSet");
            setType ??= need("Pathoschild.Stardew.Common.Utilities.InvariantSet");
            contains = tokenType.GetMethod("ApplyContains", BindingFlags.NonPublic | BindingFlags.Instance, null,
                [typeof(IEnumerable<string>), argIface], null);
            if (contains == null || contains.ReturnType != invariant || !providerIface.IsAssignableFrom(providerType) ||
                !argIface.IsAssignableFrom(argumentType)) throw new InvalidOperationException("HasMod shape");
            var pProvider = Property(tokenType, "Values", providerIface, BindingFlags.NonPublic | BindingFlags.Instance);
            var pName = Property(tokenType, "Name", typeof(string));
            var pNormalize = Property(tokenType, "NormalizeValue", typeof(Func<string, string>));
            var pRaw = Property(argumentType, "Raw", typeof(string));
            var pParsed = Property(argumentType, "Parsed", typeof(string[]));
            var field = providerType.GetField("Values", BindingFlags.NonPublic | BindingFlags.Instance);
            if (field?.FieldType != invariant || !field.IsInitOnly) throw new InvalidOperationException("immutable provider shape");
            var nativeSets = need("ContentPatcher.Framework.InvariantSets");
            nativeTrue = nativeSets.GetField("True", BindingFlags.Static | BindingFlags.Public)?.GetValue(null);
            nativeFalse = nativeSets.GetField("False", BindingFlags.Static | BindingFlags.Public)?.GetValue(null);
            if (nativeTrue?.GetType() != setType || nativeFalse?.GetType() != setType ||
                nativeTrue is not IReadOnlySet<string> yes || !yes.SetEquals(["true"]) ||
                nativeFalse is not IReadOnlySet<string> no || !no.SetEquals(["false"])) throw new InvalidOperationException("native boolean sets");
            var hasModValues = providerType.GetMethod("GetValues")!;
            var overlaps = setType.GetMethod("Overlaps", [typeof(IEnumerable<string>)])!;
            var member = setType.GetMethod("Contains", [typeof(string)])!;
            hasModGuards = [contains, pProvider.GetMethod!, pName.GetMethod!, pNormalize.GetMethod!,
                pRaw.GetMethod!, pParsed.GetMethod!, hasModValues, overlaps, member,
                nativeSets.GetMethod("FromValue", [typeof(bool)])!];
            if (hasModGuards.Any(Foreign)) { hasModReason = "foreign HasMod owner"; return; }
            provider = Get<object?>(pProvider); name = Get<string?>(pName); normalize = Get<object?>(pNormalize);
            providerValues = Get<object?>(field); raw = Get<string?>(pRaw); parsed = Get<string[]>(pParsed);
            harmony.Patch(contains, prefix: Hook(nameof(HasModPrefix)));
            hasModEnabled = true; hasModReason = "installed: native immutable installed-mod membership";
        }
        catch (Exception ex) { hasModReason = "refused: " + ex.GetType().Name; if (contains != null) Unpatch(contains); }
    }

    // Verify guards once per qualified recursive construction scope rather
    // than doing multiple Harmony lookups for every literal expression.
    internal static (bool Constants, bool HasMod) QualifyScope(CpHookOwnership.Snapshot? snapshot = null)
    {
        var r = active;
        if (r == null) return default;
        snapshot ??= new CpHookOwnership.Snapshot();
        return (r.constantsEnabled && !snapshot.AnyForeign(r.setGuards, Owner),
            r.hasModEnabled && !snapshot.AnyForeign(r.hasModGuards, Owner));
    }

    private void InstallContext(Func<string, Type> need)
    {
        if (!constantsEnabled) return;
        try
        {
            var manager = need("ContentPatcher.Framework.PatchManager");
            contextUpdate = manager.GetMethod("UpdateContext", [typeof(IGameContentHelper),
                need("Pathoschild.Stardew.Common.Utilities.IInvariantSet"),
                need("ContentPatcher.Framework.Conditions.ContextUpdateType")]);
            if (contextUpdate == null || contextUpdate.ReturnType != typeof(void)) return;
            // Observer only: no changes to manager queues, state, or exceptions;
            // CP04's exact transpiler may coexist with this scope marker.
            harmony.Patch(contextUpdate, prefix: Hook(nameof(ContextPrefix)), finalizer: Hook(nameof(ContextFinalizer)));
        }
        catch { if (contextUpdate != null) Unpatch(contextUpdate); contextUpdate = null; }
    }
    private static void ContextPrefix(out bool __state)
    {
        __state = contextScope;
        contextScope = false;
        var r = active;
        if (r?.constantsEnabled != true) return;
        try
        {
            contextScope = !new CpHookOwnership.Snapshot().AnyForeign(r.setGuards, Owner);
            if (contextScope) Interlocked.Increment(ref r.contextScopes);
        }
        catch { contextScope = false; }
    }
    private static Exception? ContextFinalizer(Exception? __exception, bool __state)
    { contextScope = __state; return __exception; }

    // Accept only a direct invariant BCL string operation, or a straight-line
    // CP wrapper whose IL loads only its string input and calls those exact
    // operations. Captured state, culture-sensitive calls, branches, random
    // providers and foreign patches cannot enter the normalized cache.
    private static bool PureStringMethod(MethodInfo method) =>
        method.DeclaringType == typeof(string) && !method.IsStatic && method.ReturnType == typeof(string) &&
        method.GetParameters().Length == 0 && method.Name is "Trim" or "TrimStart" or "TrimEnd" or "ToLowerInvariant" or "ToUpperInvariant";

    private static MethodInfo[]? InspectNormalizer(MethodInfo method)
    {
        if (PureStringMethod(method)) return [method];
        if (method.Module.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1") ||
            method.ReturnType != typeof(string) || method.GetParameters().Length != 1 ||
            method.GetParameters()[0].ParameterType != typeof(string)) return null;
        var il = method.GetMethodBody()?.GetILAsByteArray();
        if (il == null || il.Length < 2 || il.Length > 64 || il[0] != (method.IsStatic ? 0x02 : 0x03) || il[^1] != 0x2a) return null;
        var calls = new List<MethodInfo> { method };
        for (int i = 1; i < il.Length - 1;)
        {
            if (il[i] is not (0x28 or 0x6f) || i + 5 > il.Length - 1 ||
                method.Module.ResolveMethod(BitConverter.ToInt32(il, i + 1)) is not MethodInfo called || !PureStringMethod(called)) return null;
            calls.Add(called); i += 5;
        }
        return calls.ToArray();
    }

    private string? NormalizerKey(object candidate)
    {
        if (candidate is not Func<string, string> normalize || normalize.GetInvocationList().Length != 1) return null;
        try
        {
            MethodInfo method = normalize.Method;
            MethodInfo[]? guards;
            lock (normalizers)
            {
                if (!normalizers.TryGetValue(method, out guards))
                {
                    guards = InspectNormalizer(method);
                    if (normalizers.Count < 128) normalizers[method] = guards;
                }
            }
            if (guards == null || guards.Any(Foreign)) return null;
            if (method.DeclaringType == typeof(string) && normalize.Target != null) return null;
            return method.Module.ModuleVersionId + ":" + method.MetadataToken + ":";
        }
        catch { return null; }
    }

    private static bool ConstantPrefix(object? __0, object? __1, ref object __result, out (string Key, bool Normalized)? __state)
    {
        __state = null;
        var r = active;
        if (r == null || !(CpIncludeRuntime.StaticConstantsScope || contextScope) || !r.constantsEnabled) return true;
        string? normalizer = __1 == null ? "" : r.NormalizerKey(__1);
        if (normalizer == null) { Interlocked.Increment(ref r.constantNormalizedBypass); return true; }
        if (__1 != null) Interlocked.Increment(ref r.constantNormalizedEligible);
        try
        {
            string? key;
            if (__0?.GetType() == r.literalType && r.literalReady!(__0))
            {
                key = r.literalValue!(__0); Interlocked.Increment(ref r.constantLiteralEligible);
            }
            else if (__0?.GetType() == r.stringType && r.ready!(__0) &&
                (contextScope || (!r.hasTokens!(__0) && !r.mutable!(__0))))
            {
                // Native evaluation already happened. Only memoize the pure
                // split of the CURRENT ready text, never the token value.
                key = r.value!(__0); Interlocked.Increment(ref r.constantDynamicEligible);
            }
            else { Interlocked.Increment(ref r.constantOtherBypass); return true; }
            if (key == null || key.Length > 4096) return true;
            bool normalized = __1 != null;
            if (normalized) key = normalizer + key;
            var cache = normalized ? r.normalizedSets : r.sets;
            if (cache.TryGet(key, out var result)) { __result = result!; return false; }
            __state = (key, normalized);
        }
        catch { __state = null; r.constantsEnabled = false; }
        return true;
    }

    private static void ConstantPostfix(object __result, (string Key, bool Normalized)? __state)
    {
        var r = active;
        if (r?.constantsEnabled != true || __state == null || __result?.GetType() != r.setType ||
            __result is not IReadOnlySet<string> set) return;
        try { var state = __state.Value; (state.Normalized ? r.normalizedSets : r.sets).Put(state.Key, set); } catch { r.constantsEnabled = false; }
    }

    private static bool HasModPrefix(object __instance, object __0, object __1, ref object __result)
    {
        var r = active;
        if (r == null || !CpIncludeRuntime.StaticHasModScope || !r.hasModEnabled || __instance.GetType() != r.tokenType ||
            __0 is not IReadOnlySet<string> values || __0.GetType() != r.setType || __1?.GetType() != r.argumentType)
            return true;
        try
        {
            if (r.name!(__instance) != "HasMod" || r.normalize!(__instance) != null) return true;
            object? p = r.provider!(__instance);
            // No specialization after an earlier reserved argument transformed
            // the sequence. Aliases and other providers are resolved by CP.
            if (p?.GetType() != r.providerType || !ReferenceEquals(r.providerValues!(p), __0)) return true;
            string? raw = r.raw!(__1);
            if (raw == null) return true;
            string[] query = r.parsed!(__1);
            __result = ScoNativeOps.ContainsInstalled(values, raw, query) ? r.nativeTrue! : r.nativeFalse!;
            return false;
        }
        catch { r.hasModEnabled = false; return true; }
    }

    internal object Report() => new { constantsEnabled, constantsReason, constantSets = sets.Report(), normalizedSets = normalizedSets.Report(), constantLiteralEligible, constantDynamicEligible, constantNormalizedBypass, constantNormalizedEligible, constantOtherBypass, contextScopes, contextSelection = contextSelection?.Report(), hasModEnabled, hasModReason, native = ScoNativeOps.Report() };
    private void Unpatch(MethodBase m) { try { harmony.Unpatch(m, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        constantsEnabled = hasModEnabled = false;
        if (split != null) Unpatch(split);
        if (contextUpdate != null) Unpatch(contextUpdate);
        contextSelection?.Stop();
        if (contains != null) Unpatch(contains);
        if (active == this) active = null;
    }
}

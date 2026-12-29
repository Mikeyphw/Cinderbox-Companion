using System.Diagnostics;
using System.Globalization;
using System.Reflection;
using HarmonyLib;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using StardewModdingAPI;
using StardewModdingAPI.Toolkit.Serialization;

namespace CinderboxPerformance;

internal enum CpMode { Off, Profile, Replay }

public sealed class PerformanceConfig
{
    public string ContentPatcherMode { get; set; } = "Profile";
    public bool ContentPatcherHotCache { get; set; } = true;
    public bool ContentPatcherExpressions { get; set; }
    public bool ContentPatcherPatchEvaluation { get; set; }
    public bool ContentPatcherAssetCache { get; set; }
    public bool ContentPatcherTexturePatches { get; set; }
    public bool ContentPatcherMapPatches { get; set; }
}

// One narrow non-generic Newtonsoft entry point, scoped by the verified CP call sites.
// Never patch a closed generic method (Mono generic sharing can affect unrelated mods).
internal sealed class CpRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP01CP02";
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static CpRuntime? active;
    [ThreadStatic] private static int scope; // 1=root, 2=include; 0=unrelated.
    private readonly CpTokenCache cache;
    private readonly CpHotCache hot = new();
    private bool hotConfigured;
    private readonly Type model;
    private readonly JsonSerializerSettings expected = JsonHelper.CreateDefaultSettings();
    private readonly string identity;
    private readonly bool overlap;
    private readonly MethodBase[] methods;
    private readonly Harmony harmony = new(Owner);
    private CpMode mode;
    private long rootLoads, includeLoads, rootMsTicks, includeMsTicks,
        parseCalls, parseTicks, hits, misses, writes, bypasses, failures, admissionTicks,
        includeParseCalls, includeParseTicks, hotHits, diskHits, hotPromotions;
    private string reason = "not installed";

    private CpRuntime(Type model, Assembly cp, CpTokenCache cache, bool overlap, CpMode mode, MethodBase[] methods, bool hotEnabled)
    {
        this.model = model;
        this.cache = cache;
        this.overlap = overlap;
        this.mode = mode;
        this.methods = methods;
        SetHotCache(hotEnabled);
        identity = string.Join("|", "CP-token-v1", SupportedBuild, cp.ManifestModule.ModuleVersionId,
            typeof(JsonHelper).Assembly.ManifestModule.ModuleVersionId, typeof(JsonConvert).Assembly.ManifestModule.ModuleVersionId,
            Environment.Version);
    }

    internal static CpRuntime? Install(IModHelper helper, IMonitor monitor, CpMode mode, bool overlap, bool hotEnabled, out string reason)
    {
        reason = "disabled";
        if (mode == CpMode.Off) return null;
        if (active != null) { reason = "already installed"; return null; }
        CpRuntime? instance = null;
        try
        {
            var cpInfo = helper.ModRegistry.Get("Pathoschild.ContentPatcher");
            if (cpInfo?.Manifest.Version.ToString() != "2.9.1") { reason = "requires Content Patcher 2.9.1"; return null; }
            Assembly? cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (cp?.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != SupportedBuild)
            { reason = "unqualified Content Patcher build"; return null; }
            var type = cp.GetType("ContentPatcher.Framework.ConfigModels.ContentConfig", throwOnError: true)!;
            var root = cp.GetType("ContentPatcher.Framework.RawContentPack", true)!
                .GetMethod("TryReloadContent", [typeof(string).MakeByRefType()]);
            var include = cp.GetType("ContentPatcher.Framework.Patches.IncludePatch", true)!
                .GetMethod("AttemptLoad", Type.EmptyTypes);
            var json = typeof(JsonConvert).GetMethod("DeserializeObject", [typeof(string), typeof(Type), typeof(JsonSerializerSettings)]);
            if (root?.ReturnType != typeof(bool) || include?.ReturnType != typeof(void) || json?.ReturnType != typeof(object)
                || json.IsGenericMethod || root.IsStatic || include.IsStatic || !json.IsStatic)
            { reason = "unsupported method signatures"; return null; }
            MethodBase[] targets = [root, include, json];
            if (targets.Any(HasForeignOwner)) { reason = "existing Harmony owner on CP/JSON target"; return null; }
            if (overlap && mode == CpMode.Replay) mode = CpMode.Profile;
            instance = new CpRuntime(type, cp, new CpTokenCache(Path.Combine(helper.DirectoryPath, "cache", "cp-v1")), overlap, mode, targets, hotEnabled);
            active = instance;
            instance.Patch(root, nameof(RootPrefix), null, nameof(ScopeFinalizer));
            instance.Patch(include, nameof(IncludePrefix), null, nameof(ScopeFinalizer));
            instance.Patch(json, nameof(JsonPrefix), nameof(JsonPostfix), nameof(JsonFinalizer));
            reason = instance.reason = overlap ? "profile only: potential optimizer overlap" : "scoped CP JSON hooks installed";
            return instance;
        }
        catch (Exception ex)
        {
            if (instance != null) instance.Stop();
            reason = "hook installation refused: " + ex.GetType().Name;
            monitor.Log("CP adapter inactive: " + reason, LogLevel.Warn);
            return null;
        }
    }

    private static bool HasForeignOwner(MethodBase method) =>
        Harmony.GetPatchInfo(method)?.Owners.Any(owner => owner != Owner) == true;

    private void Patch(MethodBase method, string prefix, string? postfix, string finalizer)
    {
        static HarmonyMethod Hook(string name) => new(typeof(CpRuntime), name);
        harmony.Patch(method, prefix: Hook(prefix), postfix: postfix is null ? null : Hook(postfix), finalizer: Hook(finalizer));
    }

    internal void Stop()
    {
        mode = CpMode.Off;
        hot.SetEnabled(false);
        if (active == this) active = null;
        foreach (var method in methods)
            try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { /* fail closed: active is null */ }
    }

    internal bool SetMode(CpMode requested)
    {
        if (requested == CpMode.Replay && (overlap || methods.Any(HasForeignOwner))) return false;
        mode = requested;
        hot.SetEnabled(hotConfigured && mode == CpMode.Replay);
        return true;
    }

    internal void SetHotCache(bool enabled)
    {
        hotConfigured = enabled;
        hot.SetEnabled(enabled && mode == CpMode.Replay);
    }

    private sealed record ScopeFrame(int Previous, int Kind, long Start, CpRuntime Runtime);

    private static void RootPrefix(out ScopeFrame? __state) => Begin(1, out __state);
    private static void IncludePrefix(out ScopeFrame? __state) => Begin(2, out __state);
    private static void Begin(int kind, out ScopeFrame? state)
    {
        state = null;
        var runtime = active;
        if (runtime == null || runtime.mode == CpMode.Off) return;
        state = new ScopeFrame(scope, kind, Stopwatch.GetTimestamp(), runtime);
        scope = kind;
    }

    private static Exception? ScopeFinalizer(Exception? __exception, ScopeFrame? __state)
    {
        if (__state != null)
        {
            scope = __state.Previous;
            long elapsed = Stopwatch.GetTimestamp() - __state.Start;
            if (__state.Kind == 1)
            { Interlocked.Increment(ref __state.Runtime.rootLoads); Interlocked.Add(ref __state.Runtime.rootMsTicks, elapsed); }
            else
            { Interlocked.Increment(ref __state.Runtime.includeLoads); Interlocked.Add(ref __state.Runtime.includeMsTicks, elapsed); }
        }
        return __exception;
    }

    private sealed class ParseFrame(CpRuntime runtime, bool include)
    {
        internal readonly CpRuntime Runtime = runtime;
        internal readonly bool Include = include;
        internal readonly long Start = Stopwatch.GetTimestamp();
        internal string? Key;
        internal bool Replayed;
    }

    private static bool JsonPrefix(string value, Type type, JsonSerializerSettings? settings, ref object? __result, out ParseFrame? __state)
    {
        __state = null;
        var runtime = active;
        if (runtime == null || scope == 0 || type != runtime.model || runtime.mode == CpMode.Off) return true;
        __state = new ParseFrame(runtime, scope == 2);
        if (runtime.mode != CpMode.Replay) return true;
        try
        {
            if (runtime.overlap || runtime.methods.Any(HasForeignOwner))
            { runtime.SetMode(CpMode.Profile); runtime.reason = "profile only: conflicting owner detected"; return true; }
            if (value == null || value.Length > CpTokenCache.MaxSourceChars || !runtime.SettingsMatch(settings))
            { Interlocked.Increment(ref runtime.bypasses); return true; }
            string identity = runtime.identity + "|" + CultureInfo.CurrentCulture.Name + "|" + CultureInfo.CurrentUICulture.Name;
            __state.Key = CpTokenCache.Key(identity, value);
            JToken? token = null;
            bool fromHot = __state.Include && runtime.hot.TryGet(__state.Key, out token);
            if (fromHot || runtime.cache.TryRead(__state.Key, out token))
            {
                // Promote only disk-verified trees; isolate before deserializing.
                if (!fromHot && __state.Include && runtime.hot.TryPromote(__state.Key, token!))
                    Interlocked.Increment(ref runtime.hotPromotions);
                object? result = Replay(token!, type, settings!);
                if (result != null)
                {
                    __result = result;
                    __state.Replayed = true;
                    Interlocked.Increment(ref runtime.hits);
                    if (fromHot) Interlocked.Increment(ref runtime.hotHits);
                    else Interlocked.Increment(ref runtime.diskHits);
                    return false;
                }
                runtime.hot.Forget(__state.Key);
            }
            Interlocked.Increment(ref runtime.misses);
        }
        catch (Exception)
        {
            // Never fail CP or retain an uncertain cache admission.
            if (__state.Key != null) runtime.hot.Forget(__state.Key);
            __state.Key = null;
            Interlocked.Increment(ref runtime.failures);
        }
        return true;
    }

    private static void JsonPostfix(string value, Type type, JsonSerializerSettings? settings, object? __result, ParseFrame? __state)
    {
        if (__state == null) return;
        var runtime = __state.Runtime;
        Interlocked.Increment(ref runtime.parseCalls);
        long elapsed = Stopwatch.GetTimestamp() - __state.Start;
        Interlocked.Add(ref runtime.parseTicks, elapsed);
        if (__state.Include)
        {
            Interlocked.Increment(ref runtime.includeParseCalls);
            Interlocked.Add(ref runtime.includeParseTicks, elapsed);
        }
        if (runtime.mode != CpMode.Replay || __state.Replayed || __state.Key == null || __result == null || settings == null) return;
        long now = Stopwatch.GetTimestamp();
        try
        {
            // Cold misses remain authoritative. Only admit token trees that reproduce the
            // actual SMAPI model's serialized representation with the same settings.
            if (!CpTokenCache.TryParse(value, out JToken? token))
            { Interlocked.Increment(ref runtime.bypasses); return; }
            object? replay = Replay(token!, type, settings);
            if (replay == null || !string.Equals(JsonConvert.SerializeObject(__result, type, settings),
                    JsonConvert.SerializeObject(replay, type, settings), StringComparison.Ordinal))
            { Interlocked.Increment(ref runtime.bypasses); return; }
            if (runtime.cache.TryWrite(__state.Key, token!)) Interlocked.Increment(ref runtime.writes);
            else Interlocked.Increment(ref runtime.bypasses);
        }
        catch (Exception) { Interlocked.Increment(ref runtime.failures); }
        finally { Interlocked.Add(ref runtime.admissionTicks, Stopwatch.GetTimestamp() - now); }
    }

    private static Exception? JsonFinalizer(Exception? __exception, ParseFrame? __state)
    {
        // Preserve normal SMAPI bad-JSON errors and curly-quote fallback.
        if (__exception != null && __state != null) Interlocked.Increment(ref __state.Runtime.failures);
        return __exception;
    }

    private static object? Replay(JToken token, Type type, JsonSerializerSettings settings)
    {
        using var reader = token.CreateReader();
        return Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
    }

    private bool SettingsMatch(JsonSerializerSettings? settings)
    {
        if (settings == null || JsonConvert.DefaultSettings != null) return false;
        foreach (var prop in typeof(JsonSerializerSettings).GetProperties(BindingFlags.Instance | BindingFlags.Public))
        {
            if (!prop.CanRead || prop.GetIndexParameters().Length != 0 || prop.Name == nameof(JsonSerializerSettings.Converters)) continue;
            if (!Equals(prop.GetValue(settings), prop.GetValue(expected))) return false;
        }
        if (settings.Converters.Count != expected.Converters.Count) return false;
        for (int i = 0; i < settings.Converters.Count; i++)
        {
            object a = settings.Converters[i], b = expected.Converters[i];
            if (a.GetType() != b.GetType()) return false;
            foreach (var prop in a.GetType().GetProperties(BindingFlags.Instance | BindingFlags.Public))
                if (prop.CanRead && prop.GetIndexParameters().Length == 0 && !Equals(prop.GetValue(a), prop.GetValue(b))) return false;
        }
        return true;
    }

    private static double Ms(long ticks) => Math.Round(ticks * 1000d / Stopwatch.Frequency, 3);
    internal bool IsActive => mode != CpMode.Off;
    internal object Report()
    {
        var ram = hot.Snapshot();
        return new
        {
            mode = mode.ToString(), reason, rootLoads, includeLoads, rootMs = Ms(rootMsTicks), includeMs = Ms(includeMsTicks),
            parseCalls, parseMs = Ms(parseTicks), admissionMs = Ms(admissionTicks), hits, misses, writes, bypasses, failures,
            includeParseCalls, includeParseMs = Ms(includeParseTicks), hotHits, diskHits, hotPromotions,
            hotEnabled = ram.Enabled, hotEntries = ram.Count, hotEstimatedBytes = ram.EstimatedBytes, hotEvictions = ram.Evictions
        };
    }
}

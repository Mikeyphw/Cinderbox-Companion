using System.Diagnostics;
using System.Globalization;
using System.Reflection;
using HarmonyLib;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using StardewModdingAPI;
using StardewModdingAPI.Toolkit.Serialization;

namespace CinderboxPerformance;

// One narrow non-generic Newtonsoft entry point, scoped by the verified CP call sites.
// Never patch a closed generic method (Mono generic sharing can affect unrelated mods).
internal sealed class CpRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP01CP02";
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid SupportedMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpRuntime? active;
    [ThreadStatic] private static int scope; // 1=root, 2=include; 0=unrelated.
    private readonly CpTokenCache cache;
    private readonly CpHotCache hot = new();
    private readonly CpAdaptiveReplayCache adaptive = new();
    private readonly bool adaptiveConfigured, adaptiveRequested;
    private long tapeAdmissionTicks, tapeReplayTicks, tapeQualified, tapeParityRefused, tapeFailures;
    private bool hotConfigured;
    private long scoReplayHits;
    private readonly Type model;
    private readonly ScoIncludeIdentity? includeIdentity;
    private readonly JsonSerializerSettings expected = JsonHelper.CreateDefaultSettings();
    private readonly JsonSerializerSettings? coreExpected = CreateCoreSettings();
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, long> admissionReasons = new();

    // SCore.RunInteractively appends these five stateless converters to the shared
    // Toolkit JsonHelper before constructing content packs. Match exact types/order.
    internal static JsonSerializerSettings? CreateCoreSettings()
    {
        try
        {
            var smapi = typeof(IModHelper).Assembly;
            var pin = typeof(CpRuntime).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
                .SingleOrDefault(a => a.Key == "CinderboxSmapiMvid")?.Value;
            if (!Guid.TryParse(pin, out var expectedMvid) || smapi.ManifestModule.ModuleVersionId != expectedMvid) return null;
            var result = JsonHelper.CreateDefaultSettings();
            foreach (string name in new[] { "ColorConverter", "KeybindConverter", "PointConverter", "Vector2Converter", "RectangleConverter" })
            {
                var type = smapi.GetType("StardewModdingAPI.Framework.Serialization." + name, true)!;
                if (Activator.CreateInstance(type, nonPublic: true) is not JsonConverter converter) return null;
                result.Converters.Add(converter);
            }
            return result;
        }
        catch { return null; }
    }
    private void Bypass(string why)
    {
        Interlocked.Increment(ref bypasses);
        admissionReasons.AddOrUpdate(why, 1, (_, count) => count + 1);
    }
    private void CountFailure(string why)
    {
        Interlocked.Increment(ref failures);
        admissionReasons.AddOrUpdate(why, 1, (_, count) => count + 1);
    }
    private readonly string identity;
    private readonly MethodBase[] methods;
    private readonly Harmony harmony = new(Owner);
    private CpMode mode;
    private long rootLoads, includeLoads, rootMsTicks, includeMsTicks,
        parseCalls, parseTicks, hits, misses, writes, bypasses, failures, admissionTicks,
        includeParseCalls, includeParseTicks, hotHits, diskHits, hotPromotions, negativeHits, negativeWrites, paritySamples;
    private string reason = "not installed";

    private CpRuntime(Type model, Assembly cp, CpTokenCache cache, CpMode mode, MethodBase[] methods, bool hotEnabled, bool adaptiveEnabled)
    {
        this.model = model;
        includeIdentity = ScoRuntime.NativeTraceRequested ? ScoIncludeIdentity.Create(cp.GetType("ContentPatcher.Framework.Patches.IPatch"),
            cp.GetType("ContentPatcher.Framework.Patches.IncludePatch")) : null;
        this.cache = cache;
        this.mode = mode;
        this.methods = methods;
        adaptiveRequested = adaptiveEnabled;
        adaptiveConfigured = adaptiveEnabled && cp.ManifestModule.ModuleVersionId == SupportedMvid;
        SetHotCache(hotEnabled);
        identity = string.Join("|", "CP-token-v3", SupportedBuild, cp.ManifestModule.ModuleVersionId,
            typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId, typeof(JsonHelper).Assembly.ManifestModule.ModuleVersionId, typeof(JsonConvert).Assembly.ManifestModule.ModuleVersionId,
            Environment.Version);
    }

    internal static CpRuntime? Install(IModHelper helper, IMonitor monitor, CpMode mode, bool hotEnabled, bool adaptiveEnabled, out string reason)
    {
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns optimization"; return null; }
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
            if (targets.Any(HasForeignOwner)) { reason = "existing Harmony owner on CP/JSON target: " + CpHookOwnership.Summary(targets, Owner); return null; }
            instance = new CpRuntime(type, cp, new CpTokenCache(Path.Combine(helper.DirectoryPath, "cache", "cp-v1")), mode, targets, hotEnabled, adaptiveEnabled);
            active = instance;
            instance.Patch(root, nameof(RootPrefix), null, nameof(ScopeFinalizer));
            instance.Patch(include, nameof(IncludePrefix), null, nameof(ScopeFinalizer));
            instance.Patch(json, nameof(JsonPrefix), nameof(JsonPostfix), nameof(JsonFinalizer));
            reason = instance.reason = "scoped CP JSON hooks installed";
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
        CpHookOwnership.HasForeign(method, Owner);

    private void Patch(MethodBase method, string prefix, string? postfix, string finalizer)
    {
        static HarmonyMethod Hook(string name) => new(typeof(CpRuntime), name);
        harmony.Patch(method, prefix: Hook(prefix), postfix: postfix is null ? null : Hook(postfix), finalizer: Hook(finalizer));
    }

    internal void Stop()
    {
        mode = CpMode.Off;
        hot.SetEnabled(false);
        adaptive.SetEnabled(false);
        if (active == this) active = null;
        foreach (var method in methods)
            try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { /* fail closed: active is null */ }
    }

    internal bool SetMode(CpMode requested)
    {
        if (requested == CpMode.Replay && methods.Any(HasForeignOwner)) return false;
        mode = requested;
        SetHotCache(hotConfigured);
        return true;
    }

    internal void SetHotCache(bool enabled)
    {
        hotConfigured = enabled;
        hot.SetEnabled(enabled && mode == CpMode.Replay && !adaptiveConfigured);
        adaptive.SetEnabled(enabled && mode == CpMode.Replay && adaptiveConfigured);
    }

    private sealed record ScopeFrame(int Previous, int Kind, long Start, CpRuntime Runtime, ScoRuntime.IncludeTrace? Trace);

    private static void RootPrefix(out ScopeFrame? __state) => Begin(1, null, out __state);
    private static void IncludePrefix(object __instance, out ScopeFrame? __state) => Begin(2, __instance, out __state);
    private static void Begin(int kind, object? patch, out ScopeFrame? state)
    {
        state = null;
        var runtime = active;
        if (runtime == null || runtime.mode == CpMode.Off) return;
        state = new ScopeFrame(scope, kind, Stopwatch.GetTimestamp(), runtime, kind == 2 && patch != null ? ScoRuntime.EnterInclude(runtime.includeIdentity, patch) : null);
        scope = kind;
    }

    private static Exception? ScopeFinalizer(Exception? __exception, ScopeFrame? __state)
    {
        if (__state != null)
        {
            scope = __state.Previous;
            ScoRuntime.ExitInclude(__state.Trace);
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
        internal string? Profile;
        internal string? ScoKey;
        internal bool Replayed;
        internal bool ScoReplayed;
    }

    private static bool JsonPrefix(string value, Type type, JsonSerializerSettings? settings, ref object? __result, out ParseFrame? __state)
    {
        __state = null;
        ScoRuntime.ObserveJson(value, type);
        var runtime = active;
        if (runtime == null || type != runtime.model ||
            (scope == 0 && (runtime.mode == CpMode.Replay || !ScoRuntime.CanReplay(type, value)))) return true;
        __state = new ParseFrame(runtime, scope == 2);
        if (runtime.mode != CpMode.Replay)
        {
            // Standalone profiling mode uses the same qualified source key as combined replay.
            // A matching native serializer and scoped pack read are mandatory.
            try
            {
                if (ScoRuntime.CanReplay(type, value) && !runtime.methods.Any(HasForeignOwner) &&
                    runtime.SettingsMatch(settings, out string scoProfile) == null)
                {
                    string scoIdentity = runtime.identity + "|" + scoProfile + "|" + CultureInfo.CurrentCulture.Name +
                        "|" + CultureInfo.CurrentUICulture.Name + "|" + TimeZoneInfo.Local.Id;
                    __state.ScoKey = ScoCompiledReplay.SharedKey(CpTokenCache.Key(scoIdentity, value));
                    __state.Profile = scoProfile;
                    if (ScoRuntime.TryReplay(__state.ScoKey, type, settings!, out var compiled))
                    {
                        __result = compiled;
                        __state.Replayed = true;
                        __state.ScoReplayed = true;
                        return false;
                    }
                }
            }
            catch { __state.ScoKey = null; }
            return true;
        }
        try
        {
            if (runtime.methods.Any(HasForeignOwner))
            { runtime.SetMode(CpMode.Profile); runtime.reason = "profile only: conflicting owner detected"; return true; }
            if (value == null || value.Length > CpTokenCache.MaxSourceChars)
            { runtime.Bypass("source-null-or-oversize"); return true; }
            string? refusal = runtime.SettingsMatch(settings, out string profile);
            if (refusal != null) { runtime.Bypass(refusal); return true; }
            string identity = runtime.identity + "|" + profile + "|" + CultureInfo.CurrentCulture.Name + "|" + CultureInfo.CurrentUICulture.Name + "|" + TimeZoneInfo.Local.Id;
            __state.Key = CpTokenCache.Key(identity, value);
            __state.Profile = profile;
            if (ScoRuntime.CanReplay(type, value))
                __state.ScoKey = ScoCompiledReplay.SharedKey(__state.Key);
            if (runtime.cache.TryReadRejection(__state.Key, out string rejection))
            {
                Interlocked.Increment(ref runtime.negativeHits);
                runtime.Bypass("known-" + rejection);
                __state.Key = null;
                // A rejection of the CP token representation does not reject a
                // separately qualified lexical template of the same native source.
                if (__state.ScoKey != null && ScoRuntime.TryReplay(__state.ScoKey, type, settings!, out var compact))
                {
                    __result = compact; __state.Replayed = true; __state.ScoReplayed = true; return false;
                }
                return true;
            }
            // A tape failure falls back to the verified legacy disk path, not a
            // stale or partially materialized model. The persistent key is unchanged.
            if (__state.Include && runtime.adaptive.TryGet(__state.Key, out var tape))
            {
                long replayStart = Stopwatch.GetTimestamp();
                try
                {
                    using var reader = tape!.OpenReader();
                    var result = Newtonsoft.Json.JsonSerializer.CreateDefault(settings!).Deserialize(reader, type);
                    if (result != null)
                    {
                        __result = result;
                        __state.Replayed = true;
                        Interlocked.Increment(ref runtime.hits);
                        Interlocked.Increment(ref runtime.hotHits);
                        return false;
                    }
                    Interlocked.Increment(ref runtime.tapeFailures);
                }
                catch (Exception) { Interlocked.Increment(ref runtime.tapeFailures); }
                finally { Interlocked.Add(ref runtime.tapeReplayTicks, Stopwatch.GetTimestamp() - replayStart); }
                runtime.adaptive.Reject(__state.Key);
            }
            JToken? token = null;
            bool fromHot = __state.Include && runtime.hot.TryGet(__state.Key, out token);
            // One representation per read: CP tape/hot tree, SCO template,
            // CP disk tree, then authoritative parser. No full duplicate scan.
            if (!fromHot && __state.ScoKey != null &&
                ScoRuntime.TryReplay(__state.ScoKey, type, settings!, out var compactResult))
            {
                __result = compactResult; __state.Replayed = true; __state.ScoReplayed = true; return false;
            }
            long diskStart = !fromHot && ((runtime.adaptiveConfigured && runtime.hotConfigured && __state.Include) ||
                __state.ScoKey != null) ? Stopwatch.GetTimestamp() : 0;
            if (fromHot || runtime.cache.TryRead(__state.Key, out token))
            {
                long diskTicks = diskStart == 0 ? 0 : Stopwatch.GetTimestamp() - diskStart;
                // Promote only disk-verified trees; isolate before deserializing.
                bool promotedHot = !fromHot && __state.Include && runtime.hot.TryPromote(__state.Key, token!);
                if (promotedHot) Interlocked.Increment(ref runtime.hotPromotions);
                // Snapshot only a repeated, validated disk entry, before handing
                // its tree to any converter. The legacy result remains authoritative.
                CpReplayTape? candidate = null;
                long qualificationStart = 0;
                bool attemptedTape = false;
                if (!fromHot && __state.Include && runtime.adaptive.ShouldQualify(__state.Key, diskTicks, Interlocked.Read(ref runtime.tapeAdmissionTicks)))
                {
                    attemptedTape = true;
                    qualificationStart = Stopwatch.GetTimestamp();
                    try { candidate = CpReplayTape.Create(token!, runtime.adaptive.CandidateBudget); }
                    catch (Exception) { Interlocked.Increment(ref runtime.tapeFailures); }
                    if (candidate == null)
                    {
                        runtime.adaptive.Reject(__state.Key);
                        Interlocked.Add(ref runtime.tapeAdmissionTicks, Stopwatch.GetTimestamp() - qualificationStart);
                        qualificationStart = 0;
                    }
                }
                long qualificationBuildTicks = qualificationStart == 0 ? 0 : Stopwatch.GetTimestamp() - qualificationStart;
                object? result;
                long modelStart = Stopwatch.GetTimestamp();
                try { result = Replay(token!, type, settings!); }
                catch
                {
                    if (candidate != null)
                    {
                        Interlocked.Add(ref runtime.tapeAdmissionTicks, qualificationBuildTicks);
                        runtime.adaptive.Reject(__state.Key);
                    }
                    throw;
                }
                long modelTicks = Stopwatch.GetTimestamp() - modelStart;
                if (candidate != null)
                {
                    // Do not include baseline replay in admission overhead.
                    if (qualificationStart != 0) Interlocked.Add(ref runtime.tapeAdmissionTicks, qualificationBuildTicks);
                    runtime.QualifyTape(__state.Key, candidate, result, type, settings!);
                }
                if (result != null)
                {
                    // Do not double-qualify an adaptive tape and a SCO template.
                    // The verified CP disk model is transitively native-qualified
                    // for the identical runtime/settings/source key.
                    if (!fromHot && !promotedHot && !attemptedTape && __state.ScoKey != null &&
                        diskTicks >= Stopwatch.Frequency / 500)
                        ScoRuntime.Qualify(__state.ScoKey, value, type, settings!, result, diskTicks + modelTicks);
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
            if (__state.Key != null) { runtime.hot.Forget(__state.Key); runtime.adaptive.Reject(__state.Key); }
            __state.Key = null;
            runtime.CountFailure("cache-lookup");
        }
        return true;
    }

    private static void JsonPostfix(string value, Type type, JsonSerializerSettings? settings, object? __result, ParseFrame? __state)
    {
        if (__state == null) return;
        var runtime = __state.Runtime;
        Interlocked.Increment(ref runtime.parseCalls);
        if (__state.ScoReplayed) Interlocked.Increment(ref runtime.scoReplayHits);
        long elapsed = Stopwatch.GetTimestamp() - __state.Start;
        Interlocked.Add(ref runtime.parseTicks, elapsed);
        if (__state.Include)
        {
            Interlocked.Increment(ref runtime.includeParseCalls);
            Interlocked.Add(ref runtime.includeParseTicks, elapsed);
        }
        if (__state.ScoKey != null && !__state.Replayed && __result != null && settings != null &&
            (runtime.mode != CpMode.Replay || __state.Key == null))
        {
            try
            {
                if (runtime.SettingsMatch(settings, out string scoProfile) == null &&
                    scoProfile == __state.Profile && !runtime.methods.Any(HasForeignOwner))
                    ScoRuntime.Qualify(__state.ScoKey, value, type, settings, __result);
            }
            catch { /* authoritative native result preserved */ }
        }
        if (runtime.mode != CpMode.Replay || __state.Replayed || __state.Key == null || __result == null || settings == null) return;
        long now = Stopwatch.GetTimestamp();
        try
        {
            if (runtime.SettingsMatch(settings, out string profile) is not null || profile != __state.Profile)
            { runtime.Bypass("settings-changed"); return; }
            // Cold misses remain authoritative. Only admit token trees that reproduce the
            // actual SMAPI model's serialized representation with the same settings.
            if (!CpTokenCache.TryParse(value, out JToken? token))
            { runtime.Reject(__state.Key, "token-parse");
                if (__state.ScoKey != null) ScoRuntime.Qualify(__state.ScoKey, value, type, settings, __result);
                return; }
            object? replay = Replay(token!, type, settings);
            string authoritative = JsonConvert.SerializeObject(__result, type, settings);
            string? candidate = replay == null ? null : JsonConvert.SerializeObject(replay, type, settings);
            if (!string.Equals(authoritative, candidate, StringComparison.Ordinal))
            {
                // Diagnose a bounded sample without recording property names or values.
                // A mismatch never becomes an admission, even if the trees look similar.
                if (Interlocked.Increment(ref runtime.paritySamples) <= 64)
                    runtime.admissionReasons.AddOrUpdate("parity-shape:" + CpJsonAdmission.Difference(authoritative, candidate), 1, (_, n) => n + 1);
                runtime.Reject(__state.Key, "model-parity");
                if (__state.ScoKey != null) ScoRuntime.Qualify(__state.ScoKey, value, type, settings, __result);
                return;
            }
            if (runtime.cache.TryWrite(__state.Key, token!)) Interlocked.Increment(ref runtime.writes);
            else runtime.Bypass("cache-write");
        }
        catch (Exception) { runtime.CountFailure("cache-admission"); }
        finally { Interlocked.Add(ref runtime.admissionTicks, Stopwatch.GetTimestamp() - now); }
    }

    private void QualifyTape(string key, CpReplayTape candidate, object? baseline, Type type, JsonSerializerSettings settings)
    {
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (baseline != null)
            {
                using var reader = candidate.OpenReader();
                object? replay = Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
                if (replay != null && CpJsonAdmission.ExactModelParity(baseline, replay, type, settings))
                {
                    if (adaptive.Promote(key, candidate))
                    {
                        Interlocked.Increment(ref tapeQualified);
                        Interlocked.Increment(ref hotPromotions);
                        return;
                    }
                }
            }
            Interlocked.Increment(ref tapeParityRefused);
        }
        catch (Exception) { Interlocked.Increment(ref tapeFailures); }
        finally { Interlocked.Add(ref tapeAdmissionTicks, Stopwatch.GetTimestamp() - start); }
        adaptive.Reject(key);
    }

    private void Reject(string key, string why)
    {
        Bypass(why);
        if (cache.RememberRejection(key, why)) Interlocked.Increment(ref negativeWrites);
    }

    private static Exception? JsonFinalizer(Exception? __exception, ParseFrame? __state)
    {
        // Preserve normal SMAPI bad-JSON errors and curly-quote fallback.
        if (__exception != null && __state != null) __state.Runtime.CountFailure("authoritative-parse-error");
        return __exception;
    }

    private static object? Replay(JToken token, Type type, JsonSerializerSettings settings)
    {
        using var reader = new CpJsonAdmission.ReplayReader(token);
        return Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
    }

    private string? SettingsMatch(JsonSerializerSettings? settings, out string profile)
    {
        profile = "toolkit-default";
        if (JsonConvert.DefaultSettings != null) return "global-default-factory";
        if (settings == null) return "settings-null";
        if (settings.Converters.Count == expected.Converters.Count)
            return CpJsonAdmission.Refusal(settings, expected);
        profile = "smapi-core";
        return coreExpected == null ? "core-settings-unqualified" : CpJsonAdmission.Refusal(settings, coreExpected);
    }

    private static double Ms(long ticks) => Math.Round(ticks * 1000d / Stopwatch.Frequency, 3);
    internal CpMode CurrentMode => mode;
    internal bool IsActive => mode != CpMode.Off;
    internal bool AdaptiveActive => adaptiveConfigured && mode == CpMode.Replay && hotConfigured && !methods.Any(HasForeignOwner);
    internal object Report(bool inspectOwnership = true)
    {
        var ram = adaptiveConfigured ? adaptive.Snapshot() : hot.Snapshot();
        return new
        {
            mode = mode.ToString(), reason, ownership = inspectOwnership ? CpHookOwnership.Describe(methods, Owner) : null, rootLoads, includeLoads, rootMs = Ms(rootMsTicks), includeMs = Ms(includeMsTicks),
            parseCalls, parseMs = Ms(parseTicks), admissionMs = Ms(admissionTicks), hits, misses, writes, bypasses, failures,
            coreSettingsQualified = coreExpected != null, admissionReasons = admissionReasons.ToArray().ToDictionary(p => p.Key, p => p.Value),
            includeParseCalls, includeParseMs = Ms(includeParseTicks), hotHits, diskHits, scoReplayHits, hotPromotions, negativeHits, negativeWrites, paritySamples, persistentCache = cache.Report(),
            adaptiveRequested, adaptiveReplay = adaptiveConfigured && ram.Enabled, adaptiveMetrics = adaptive.Report(),
            tapeQualified, tapeParityRefused, tapeFailures, tapeAdmissionMs = Ms(tapeAdmissionTicks), tapeReplayMs = Ms(tapeReplayTicks),
            hotEnabled = ram.Enabled, hotEntries = ram.Count, hotEstimatedBytes = ram.EstimatedBytes, hotEvictions = ram.Evictions
        };
    }
}

using System.Diagnostics;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Text.Json;
using HarmonyLib;
using StardewModdingAPI;
using StardewModdingAPI.Toolkit.Serialization;
using System.Globalization;

namespace CinderboxPerformance;

// Scope at SMAPI's actual owned-pack boundary, not filesystem discovery. The
// wrappers delegate every native operation; only successful CP ContentConfig
// reads can be observed, from the actual parser input. One non-generic source hook at a time.
internal sealed class ScoRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO";
    private const string CpId = "Pathoschild.ContentPatcher";
    private static ScoRuntime? active;
    [ThreadStatic] private static ReadFrame? frame;
    private readonly Harmony harmony = new(Owner);
    private readonly MethodInfo target;
    private MethodInfo? sourceTarget;
    private readonly Newtonsoft.Json.JsonSerializerSettings expected = JsonHelper.CreateDefaultSettings();
    private readonly Newtonsoft.Json.JsonSerializerSettings? coreExpected = CpRuntime.CreateCoreSettings();
    private string sourceAdapter = "unavailable";
    private readonly ScoPlanCache cache;
    private readonly ScoCompiledReplay? compiled;
    private readonly string identity;
    private readonly ConditionalWeakTable<IContentPack, VirtualPack> wrappers = new();
    private readonly object gate = new();
    private readonly Dictionary<string, ScoCompiler.Plan> documents = new(StringComparer.Ordinal);
    private readonly string reportDir;
    private long reads, bypasses, failures, sourceObservations, sourceUnavailable, budgetDeferrals, budgetTicks;
    private bool enabled = true;
    private ScoRuntime(IModHelper helper, MethodInfo target, bool replay)
    {
        this.target = target;
        reportDir = Path.Combine(helper.DirectoryPath, "sco-reports");
        cache = new(Path.Combine(helper.DirectoryPath, "cache", "sco-ir-v1"));
        if (replay) compiled = new(Path.Combine(helper.DirectoryPath, "cache", "sco-compiled-v1"));
        identity = string.Join("|", typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId,
            typeof(Newtonsoft.Json.JsonConvert).Assembly.ManifestModule.ModuleVersionId, Environment.Version);
    }

    internal static ScoRuntime? Install(IModHelper helper, bool enabled, bool replay, out string reason)
    {
        reason = "disabled";
        if (!enabled) return null;
        ScoRuntime? runtime = null;
        try
        {
            if (active != null) { reason = "already installed"; return null; }
            // Resolve the real public interface implementation, including explicit
            // implementations in forks, without assuming internal type names.
            var concrete = helper.ContentPacks.GetType();
            var map = concrete.GetInterfaceMap(typeof(IContentPackHelper));
            int index = Array.FindIndex(map.InterfaceMethods, m => m.Name == "GetOwned" && m.GetParameters().Length == 0);
            if (index < 0) { reason = "missing GetOwned"; return null; }
            var method = map.TargetMethods[index];
            if (method.IsStatic || method.IsGenericMethod || method.ReturnType != typeof(IEnumerable<IContentPack>) ||
                CpHookOwnership.HasForeign(method, Owner)) { reason = "unsupported GetOwned or owner"; return null; }
            runtime = new(helper, method, replay);
            active = runtime;
            runtime.harmony.Patch(method, postfix: new HarmonyMethod(typeof(ScoRuntime), nameof(OwnedPostfix)));
            runtime.UseStandaloneSource();
            reason = "SCO virtual pack adapter installed; native content remains authoritative";
            return runtime;
        }
        catch (Exception ex)
        {
            runtime?.Stop();
            reason = "SCO refused: " + ex.GetType().Name;
            return null;
        }
    }

    private static void OwnedPostfix(object __instance, ref IEnumerable<IContentPack> __result)
    {
        var runtime = active;
        if (runtime == null || !runtime.enabled || __instance is not IModLinked linked ||
            !string.Equals(linked.ModID, CpId, StringComparison.OrdinalIgnoreCase)) return;
        try
        {
            if (CpHookOwnership.HasForeign(runtime.target, Owner)) { runtime.enabled = false; return; }
            // Actual SMAPI returns an array. Do not materialize third-party lazy iterators.
            if (__result is not IContentPack[] packs) return;
            var replacement = new IContentPack[packs.Length];
            for (int i = 0; i < packs.Length; i++)
                replacement[i] = packs[i].Manifest.ContentPackFor?.UniqueID.Equals(CpId, StringComparison.OrdinalIgnoreCase) == true
                    ? runtime.wrappers.GetValue(packs[i], p => new VirtualPack(runtime, p)) : packs[i];
            __result = replacement;
        }
        catch { runtime.failures++; }
    }

    private sealed class ReadFrame(ScoRuntime runtime, IContentPack pack, string path, bool root, Type type)
    {
        internal readonly ScoRuntime Runtime = runtime;
        internal readonly IContentPack Pack = pack;
        internal readonly string Path = path;
        internal readonly bool Root = root;
        internal readonly Type Model = type;
        internal string? Source;
    }

    // Release our source hook before CP installs its own. If CP cannot install,
    // reattach the standalone, read-scoped hook; never stack serializer patches.
    internal void ReleaseStandaloneSource()
    {
        if (sourceTarget == null) return;
        try { harmony.Unpatch(sourceTarget, HarmonyPatchType.All, Owner); }
        catch { sourceAdapter = "unpatch-refused"; return; }
        sourceTarget = null;
        sourceAdapter = "unavailable";
    }

    internal void SetSourceAdapter(bool shared)
    {
        if (shared) { sourceAdapter = "shared-cp"; return; }
        UseStandaloneSource();
    }

    private void UseStandaloneSource()
    {
        if (!enabled || sourceTarget != null) return;
        try
        {
            var method = typeof(Newtonsoft.Json.JsonConvert).GetMethod("DeserializeObject",
                [typeof(string), typeof(Type), typeof(Newtonsoft.Json.JsonSerializerSettings)]);
            if (method == null || !method.IsStatic || method.IsGenericMethod ||
                method.ReturnType != typeof(object) || CpHookOwnership.HasForeign(method, Owner))
            { sourceAdapter = "unsupported-or-foreign"; return; }
            sourceTarget = method;
            harmony.Patch(method, prefix: new HarmonyMethod(typeof(ScoRuntime), nameof(SourcePrefix)),
                postfix: new HarmonyMethod(typeof(ScoRuntime), nameof(SourcePostfix)));
            sourceAdapter = "standalone";
        }
        catch { ReleaseStandaloneSource(); sourceAdapter = "hook-refused"; }
    }

    private string? SourceKey(string source, Type type, Newtonsoft.Json.JsonSerializerSettings? settings)
    {
        if (!CanReplay(type, source) || sourceTarget == null || CpHookOwnership.HasForeign(sourceTarget, Owner) ||
            Newtonsoft.Json.JsonConvert.DefaultSettings != null || settings == null) return null;
        var reference = settings.Converters.Count == expected.Converters.Count ? expected : coreExpected;
        if (reference == null || CpJsonAdmission.Refusal(settings, reference) != null) return null;
        return ScoCompiledReplay.Key(string.Join("|", identity, type.Assembly.ManifestModule.ModuleVersionId,
            typeof(JsonHelper).Assembly.ManifestModule.ModuleVersionId, settings.Converters.Count,
            CultureInfo.CurrentCulture.Name, CultureInfo.CurrentUICulture.Name, TimeZoneInfo.Local.Id), source);
    }

    private static bool SourcePrefix(string value, Type type, Newtonsoft.Json.JsonSerializerSettings? settings,
        ref object? __result, out string? __state)
    {
        __state = null;
        ObserveJson(value, type);
        var runtime = frame?.Runtime;
        if (runtime == null) return true;
        try
        {
            __state = runtime.SourceKey(value, type, settings);
            if (__state != null && TryReplay(__state, type, settings!, out var replay))
            { __result = replay; __state = null; return false; }
        }
        catch { __state = null; }
        return true;
    }

    private static void SourcePostfix(string value, Type type, Newtonsoft.Json.JsonSerializerSettings? settings,
        object? __result, string? __state)
    {
        if (__state == null || __result == null || settings == null) return;
        try
        {
            if (frame?.Runtime.SourceKey(value, type, settings) == __state)
                Qualify(__state, value, type, settings, __result);
        }
        catch { /* native result authoritative */ }
    }

    // Shared CP01 or standalone JSON hook taps the actual source.
    internal static void ObserveJson(string source, Type type)
    {
        var current = frame;
        if (current != null && current.Model == type && source != null && source.Length <= ScoCompiler.MaxChars)
            current.Source = source;
    }

    // Called solely by the already qualified CP01 hook. No additional JSON hook.
    internal static bool CanReplay(Type type, string source) =>
        frame is { } f && f.Runtime.enabled && f.Runtime.compiled != null && f.Model == type &&
        source != null && source.Length >= ScoCompiledReplay.MinChars && source.Length <= ScoCompiler.MaxChars &&
        !CpHookOwnership.HasForeign(f.Runtime.target, Owner);

    internal static bool TryReplay(string key, Type type, Newtonsoft.Json.JsonSerializerSettings settings, out object? value)
    {
        value = null;
        var runtime = frame?.Runtime;
        if (runtime?.compiled == null || !System.Threading.Monitor.TryEnter(runtime.gate)) return false;
        try { return runtime.compiled.TryReplay(key, type, settings, out value); }
        finally { System.Threading.Monitor.Exit(runtime.gate); }
    }
    internal static void Qualify(string key, string source, Type type, Newtonsoft.Json.JsonSerializerSettings settings, object baseline)
    {
        var runtime = frame?.Runtime;
        if (runtime?.compiled == null || !System.Threading.Monitor.TryEnter(runtime.gate)) return;
        try { runtime.compiled.Qualify(key, source, type, settings, baseline); }
        finally { System.Threading.Monitor.Exit(runtime.gate); }
    }

    private static bool IsContentConfig(Type type) =>
        type.FullName == "ContentPatcher.Framework.ConfigModels.ContentConfig" &&
        type.Assembly.GetName().Name == "ContentPatcher";

    private T Read<T>(IContentPack pack, string path, bool root, Func<T> original)
    {
        if (!enabled || !IsContentConfig(typeof(T)) || !ScoCompiler.IsLiteralRelative(path) ||
            (root && !path.Equals("content.json", StringComparison.OrdinalIgnoreCase)))
            return original();
        var previous = frame;
        var current = new ReadFrame(this, pack, path, root, typeof(T));
        frame = current;
        T result;
        try { result = original(); }
        finally { frame = previous; }
        // Never mask a native exception/validation failure or supply different model.
        if (result is null) return result;
        if (!System.Threading.Monitor.TryEnter(gate)) return result;
        reads++;
        try
        {
            if (budgetTicks >= Stopwatch.Frequency / 3 || documents.Count >= 4096)
            { budgetDeferrals++; return result; }
            long start = Stopwatch.GetTimestamp();
            try
            {
                string? text = current.Source;
                if (text == null) { sourceUnavailable++; bypasses++; return result; }
                sourceObservations++;
                string key = pack.Manifest.UniqueID + "|" + path.Replace('\\', '/');
                string runtimeKey = identity + "|" + typeof(T).Assembly.ManifestModule.ModuleVersionId;
                var plan = cache.Get(runtimeKey, text, root);
                if (plan != null) documents[key] = plan with { OrderedPatches = [] };
                else { documents.Remove(key); bypasses++; }
            }
            finally { budgetTicks += Stopwatch.GetTimestamp() - start; }
        }
        catch { failures++; }
        finally { System.Threading.Monitor.Exit(gate); }
        return result;
    }

    private sealed class VirtualPack(ScoRuntime runtime, IContentPack original) : IContentPack
    {
        private IModContentHelper? content;
        public string DirectoryPath => original.DirectoryPath;
        public IManifest Manifest => original.Manifest;
        public ITranslationHelper Translation => original.Translation;
        public IModContentHelper ModContent => content ??= new VirtualContent(runtime, original, original.ModContent);
        public bool HasFile(string path) => original.HasFile(path);
        public TModel? ReadJsonFile<TModel>(string path) where TModel : class =>
            runtime.Read(original, path, true, () => original.ReadJsonFile<TModel>(path));
        public void WriteJsonFile<TModel>(string path, TModel data) where TModel : class =>
            original.WriteJsonFile(path, data);
    }
    private sealed class VirtualContent(ScoRuntime runtime, IContentPack pack, IModContentHelper original) : IModContentHelper
    {
        public string ModID => original.ModID;
        public bool DoesAssetExist<T>(string relativePath) where T : notnull => original.DoesAssetExist<T>(relativePath);
        public T Load<T>(string relativePath) where T : notnull =>
            runtime.Read(pack, relativePath, false, () => original.Load<T>(relativePath));
        public IAssetName GetInternalAssetName(string relativePath) => original.GetInternalAssetName(relativePath);
        public IAssetData GetPatchHelper<T>(T data, string? relativePath = null) where T : notnull =>
            original.GetPatchHelper(data, relativePath);
    }

    internal bool IsActive => enabled;
    internal object Report()
    {
        lock (gate) return new
        {
        schema = 2, enabled, sourceAdapter, runtimeIdentity = identity, mode = compiled == null ? "analysis-only" : "qualified-compaction", compiled = compiled?.Report(), reads, sourceObservations, sourceUnavailable, bypasses, failures,
        budgetDeferrals, documents = documents.Count, patches = documents.Values.Sum(p => p.Patches),
        includes = documents.Values.Sum(p => p.Includes), dynamicIncludes = documents.Values.Sum(p => p.DynamicIncludes),
        conditions = documents.Values.Sum(p => p.Conditions), scopes = documents.Values.Sum(p => p.LocalScopes),
        configCandidates = documents.Values.Sum(p => p.ConfigCandidates), constantCandidates = documents.Values.Sum(p => p.ConstantCandidates),
        hasModCandidates = documents.Values.Sum(p => p.HasModCandidates), consolidationCandidates = documents.Values.Sum(p => p.ConsolidationCandidates),
        unknownActions = documents.Values.Sum(p => p.UnknownActions), legacy = documents.Values.Sum(p => p.Legacy),
        graph = ScoIncludeGraph.Analyze(documents),
        tokenReferences = documents.Values.Sum(p => p.Tokens.References),
        externalTokenReferences = documents.Values.Sum(p => p.Tokens.External),
        randomTokenReferences = documents.Values.Sum(p => p.Tokens.Random),
        orderedDynamicEdges = documents.Values.Sum(p => p.Tokens.OrderedDefinitionEdges),
        semanticTransformsApplied = 0, cache = cache.Report()
        };
    }

    internal void Snapshot(string phase)
    {
        try
        {
            Directory.CreateDirectory(reportDir);
            // One bounded report per phase; no source contents, paths or config values.
            string output = Path.Combine(reportDir, "sco-" + phase + ".json");
            string temp = output + ".tmp";
            File.WriteAllText(temp, JsonSerializer.Serialize(Report(), new JsonSerializerOptions { WriteIndented = true }));
            File.Move(temp, output, true);
        }
        catch { failures++; }
    }

    internal void Stop()
    {
        enabled = false;
        ReleaseStandaloneSource();
        if (active == this) active = null;
        try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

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
    [ThreadStatic] private static IncludeTrace? includeTrace;
    internal sealed class IncludeTrace(IncludeTrace? parent, ScoIncludeIdentity.Occurrence? occurrence)
    {
        internal readonly IncludeTrace? Parent = parent;
        internal readonly ScoIncludeIdentity.Occurrence? Occurrence = occurrence;
    }
    internal static IncludeTrace? EnterInclude(ScoIncludeIdentity? adapter, object patch)
    {
        if (active?.enabled != true) return null;
        return includeTrace = new IncludeTrace(includeTrace, adapter?.Capture(patch));
    }
    internal static void ExitInclude(IncludeTrace? trace)
    {
        if (trace != null && ReferenceEquals(includeTrace, trace)) includeTrace = trace.Parent;
    }
    private readonly Harmony harmony = new(Owner);
    private readonly MethodInfo target;
    private MethodInfo? sourceTarget;
    private readonly Newtonsoft.Json.JsonSerializerSettings expected = JsonHelper.CreateDefaultSettings();
    private readonly Newtonsoft.Json.JsonSerializerSettings? coreExpected = CpRuntime.CreateCoreSettings();
    private string sourceAdapter = "unavailable";
    private readonly ScoPlanCache cache;
    private readonly ScoCompiledReplay? compiled;
    private ScoDependencyRuntime? dependencies;
    private ScoStaticRuntime? staticRuntime;
    private string dependencyReason = "disabled";
    private readonly string identity;
    private readonly ConditionalWeakTable<IContentPack, VirtualPack> wrappers = new();
    private readonly object gate = new();
    private readonly ScoAnalysisQueue work = new();
    private readonly System.Collections.Concurrent.ConcurrentDictionary<(string Parent, string Child, string Occurrence), int> nativeEdges = new();
    private readonly System.Collections.Concurrent.ConcurrentDictionary<(string Parent, string Child, string Occurrence), string[]> nativeScopes = new();
    private long unboundNativeEdges, edgeCount, graphBytes, nativeScopeBytes;
    private readonly Dictionary<string, long> graphWeights = new(StringComparer.Ordinal);
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, DateTimeOffset> reports = new(StringComparer.Ordinal);
    private readonly AutoResetEvent wake = new(false);
    private Thread? worker;
    private volatile bool analyze, stopping;
    private int activeNativeReads;
    private long lastLatest, loadPauses;
    private object latestReport = new { schema = 4, pending = true };
    private object? lastCompiledReport;
    private long analyzed, reportWrites, reportFailures, workerTicks, lastNativeRead, superseded;
    private readonly Dictionary<string, ScoCompiler.Plan> documents = new(StringComparer.Ordinal);
    private readonly string reportDir;
    private long reads, bypasses, failures, sourceObservations, sourceUnavailable, budgetDeferrals;
    private volatile bool enabled = true;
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
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns pack preparation"; return null; }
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
            runtime.StartWorker();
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
            if (CpNativeOwnership.HasNativeFork()) return;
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
    internal static void Qualify(string key, string source, Type type, Newtonsoft.Json.JsonSerializerSettings settings, object baseline, long referenceTicks = 0)
    {
        var runtime = frame?.Runtime;
        if (runtime?.compiled == null || !System.Threading.Monitor.TryEnter(runtime.gate)) return;
        try { runtime.compiled.Qualify(key, source, type, settings, baseline, referenceTicks); }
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
        long nativeStart = Stopwatch.GetTimestamp();
        T result;
        Interlocked.Increment(ref activeNativeReads);
        Interlocked.Exchange(ref lastNativeRead, nativeStart);
        try { result = original(); }
        finally
        {
            frame = previous;
            Interlocked.Exchange(ref lastNativeRead, Stopwatch.GetTimestamp());
            Interlocked.Decrement(ref activeNativeReads);
        }
        // Capture immutable source only; never parse, hash, serialize, inspect a
        // native model or touch the filesystem on the CP read path.
        if (result is null) return result;
        Interlocked.Increment(ref reads);
        Interlocked.Exchange(ref lastNativeRead, Stopwatch.GetTimestamp());
        try
        {
            string? text = current.Source;
            if (text == null) { Interlocked.Increment(ref sourceUnavailable); return result; }
            Interlocked.Increment(ref sourceObservations);
            string key = pack.Manifest.UniqueID + "|" + path.Replace('\\', '/');
            string runtimeKey = identity + "|" + typeof(T).Assembly.ManifestModule.ModuleVersionId;
            if (!root && includeTrace is { } trace)
            {
                var occurrence = trace.Occurrence;
                if (occurrence == null) Interlocked.Increment(ref unboundNativeEdges);
                else
                {
                    var edge = (pack.Manifest.UniqueID + "|" + occurrence.ParentPath, key, occurrence.IndexPath);
                    if (nativeEdges.TryGetValue(edge, out _))
                        nativeEdges.AddOrUpdate(edge, 1, (_, count) => count == int.MaxValue ? count : count + 1);
                    else if (Interlocked.Increment(ref edgeCount) <= 16384)
                    {
                        if (!nativeEdges.TryAdd(edge, 1))
                        { Interlocked.Decrement(ref edgeCount); nativeEdges.AddOrUpdate(edge, 1, (_, count) => count == int.MaxValue ? count : count + 1); }
                    }
                    else { Interlocked.Decrement(ref edgeCount); Interlocked.Increment(ref unboundNativeEdges); }
                    if (occurrence.LocalNames is { } names && nativeEdges.ContainsKey(edge) && !nativeScopes.ContainsKey(edge))
                    {
                        long cost = 128 + names.Sum(n => 64L + 2L * n.Length);
                        if (Interlocked.Add(ref nativeScopeBytes, cost) > 4L * 1024 * 1024 || !nativeScopes.TryAdd(edge, names))
                            Interlocked.Add(ref nativeScopeBytes, -cost);
                    }
                }
            }
            if (work.Offer(key, runtimeKey, text, root, Stopwatch.GetTimestamp() - nativeStart)) wake.Set();
            else Interlocked.Increment(ref budgetDeferrals);
        }
        catch { Interlocked.Increment(ref failures); }
        return result;
    }

    private void StartWorker()
    {
        worker = new Thread(WorkerLoop) { IsBackground = true, Name = "Cinderbox SCO compiler" };
        try { worker.Priority = ThreadPriority.BelowNormal; } catch { }
        worker.Start();
    }

    internal void PauseAnalysis()
    {
        analyze = false;
        Interlocked.Increment(ref loadPauses);
    }

    internal void BeginAnalysis()
    {
        Interlocked.Exchange(ref lastNativeRead, Stopwatch.GetTimestamp());
        analyze = true;
        if (!stopping) wake.Set();
    }

    private void WorkerLoop()
    {
        bool dirty = false;
        // No game/SMAPI APIs or native models on this thread.
        while (!stopping)
        {
            foreach (string phase in reports.Keys)
            {
                if (stopping) break;
                if (reports.TryRemove(phase, out var requestedAt)) { WriteSnapshot(phase, requestedAt); dirty = true; }
            }
            if (ScoAnalysisQueue.CanAnalyze(analyze, Volatile.Read(ref activeNativeReads), Stopwatch.GetTimestamp() - Interlocked.Read(ref lastNativeRead)) && work.TryTake(out var job) && job != null)
            {
                long start = Stopwatch.GetTimestamp();
                try
                {
                    var plan = cache.Get(job.Identity, job.Source, job.Root);
                    if (!work.Complete(job, plan != null))
                    { ForgetGraph(job.Key); superseded++; }
                    else if (plan != null)
                    {
                        // Keep graph summaries bounded; complete ordered templates live in the indexed store.
                        ForgetGraph(job.Key);
                        var includeNodes = plan.OrderedPatches.Where(p => p.LiteralInclude != null)
                            .Select(p => p with { Fields = [] }).ToArray();
                        long weight = 1024 + 2L * job.Key.Length + includeNodes.Sum(p => 160L + 2L * (p.LiteralInclude?.Length ?? 0) +
                            (p.LocalNames ?? []).Sum(n => 64L + 2L * n.Length)) + plan.LiteralIncludes.Sum(n => 64L + 2L * n.Length) +
                            plan.Scope.Unresolved.Sum(n => 64L + 2L * n.Length) +
                            plan.Scope.PackSymbols.Config.Sum(n => 64L + 2L * n.Length) +
                            plan.Scope.PackSymbols.Dynamic.Sum(n => 64L + 2L * n.Length) +
                            plan.Scope.PackSymbols.Aliases.Sum(a => 128L + 2L * (a.Name.Length + a.Target.Length));
                        if (documents.Count < 4096 && graphBytes + weight <= 24L * 1024 * 1024)
                        {
                            documents[job.Key] = plan with { OrderedPatches = includeNodes, Scope = plan.Scope.SummaryOnly() };
                            graphWeights[job.Key] = weight; graphBytes += weight;
                        }
                        else Interlocked.Increment(ref budgetDeferrals);
                    }
                    else { ForgetGraph(job.Key); Interlocked.Increment(ref bypasses); }
                    Interlocked.Increment(ref analyzed);
                }
                catch { work.Complete(job); ForgetGraph(job.Key); Interlocked.Increment(ref failures); }
                finally { workerTicks += Stopwatch.GetTimestamp() - start; }
                dirty = true;
                // Yield between units; never perform an unbounded startup burst.
                Thread.Sleep(ScoAnalysisQueue.YieldMs(Stopwatch.GetTimestamp() - start,
                    Stopwatch.GetTimestamp() - Interlocked.Read(ref lastNativeRead)));
                continue;
            }
            long now = Stopwatch.GetTimestamp();
            if (ScoAnalysisQueue.LatestDue(now, lastLatest, dirty))
            { WriteSnapshot("latest", DateTimeOffset.UtcNow); lastLatest = now; dirty = false; }
            wake.WaitOne(250);
        }
    }

    private void ForgetGraph(string key)
    {
        documents.Remove(key);
        if (graphWeights.Remove(key, out long weight)) graphBytes -= weight;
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

    internal void InstallDependencies(IModHelper helper)
    {
        if (enabled && compiled != null)
        {
            dependencies = ScoDependencyRuntime.Install(helper, out dependencyReason);
            staticRuntime = ScoStaticRuntime.Install(helper);
        }
    }

    internal bool IsActive => enabled;
    internal static bool NativeTraceRequested => active?.enabled == true;
    internal object Report() => Volatile.Read(ref latestReport);

    // Worker-only graph/cache access. Never wait on the game-thread replay lock.
    private object BuildReport(string phase, DateTimeOffset requestedAt)
    {
        if (System.Threading.Monitor.TryEnter(gate))
        {
            try { lastCompiledReport = compiled?.Report(); }
            finally { System.Threading.Monitor.Exit(gate); }
        }
        return new
        {
        schema = 4, phase, requestedAt, publishedAt = DateTimeOffset.UtcNow, enabled, sourceAdapter, runtimeIdentity = identity, mode = compiled == null ? "analysis-only" : "qualified-compaction",
        compiled = lastCompiledReport, reads = Interlocked.Read(ref reads), sourceObservations = Interlocked.Read(ref sourceObservations),
        sourceUnavailable = Interlocked.Read(ref sourceUnavailable), bypasses = Interlocked.Read(ref bypasses), failures = Interlocked.Read(ref failures),
        analyzed, superseded, loadPauses = Interlocked.Read(ref loadPauses), analysisAllowed = analyze, scheduling = work.Report(), workerMs = workerTicks * 1000d / Stopwatch.Frequency, reportWrites, reportFailures,
        budgetDeferrals = Interlocked.Read(ref budgetDeferrals), graphBytes, documents = documents.Count, patches = documents.Values.Sum(p => p.Patches),
        includes = documents.Values.Sum(p => p.Includes), dynamicIncludes = documents.Values.Sum(p => p.DynamicIncludes),
        conditions = documents.Values.Sum(p => p.Conditions), scopes = documents.Values.Sum(p => p.LocalScopes),
        configCandidates = documents.Values.Sum(p => p.ConfigCandidates), constantCandidates = documents.Values.Sum(p => p.ConstantCandidates),
        hasModCandidates = documents.Values.Sum(p => p.HasModCandidates), consolidationCandidates = documents.Values.Sum(p => p.ConsolidationCandidates),
        unknownActions = documents.Values.Sum(p => p.UnknownActions), legacy = documents.Values.Sum(p => p.Legacy),
        graph = ScoIncludeGraph.Analyze(documents),
        nativeIncludeGraph = new { edges = nativeEdges.Count, occurrences = nativeEdges.Values.Sum(x => (long)x),
            unbound = Interlocked.Read(ref unboundNativeEdges), scopedOccurrences = nativeScopes.Count,
            inheritedCandidates = nativeScopes.Sum(pair => documents.TryGetValue(pair.Key.Child, out var child)
                ? (long)child.Scope.Unresolved.Count(name => pair.Value.Contains(name, StringComparer.OrdinalIgnoreCase)) : 0L),
            scopeBytes = Interlocked.Read(ref nativeScopeBytes) },
        scopeGraph = new { references = documents.Values.Sum(p => (long)p.Scope.References),
            localBindings = documents.Values.Sum(p => (long)p.Scope.LocalBindings),
            aliasBindings = documents.Values.Sum(p => (long)p.Scope.AliasBindings),
            aliasCycles = documents.Values.Sum(p => (long)p.Scope.AliasCycles),
            definitionEdges = documents.Values.Sum(p => (long)p.Scope.DefinitionEdges),
            localEdges = documents.Values.Sum(p => (long)p.Scope.LocalEdges),
            lexicalHits = documents.Values.Sum(p => (long)p.Scope.LexicalHits),
            truncated = documents.Values.Count(p => p.Scope.Truncated) },
        tokenReferences = documents.Values.Sum(p => p.Tokens.References),
        externalTokenReferences = documents.Values.Sum(p => p.Tokens.External),
        randomTokenReferences = documents.Values.Sum(p => p.Tokens.Random),
        orderedDynamicEdges = documents.Values.Sum(p => p.Tokens.OrderedDefinitionEdges),
        semanticTransformsApplied = 0, runtimeDependencies = dependencies?.Report(), dependencyReason, staticExpressions = staticRuntime?.Report(), cache = cache.Report()
        };
    }

    internal void Snapshot(string phase)
    {
        if (stopping) return;
        reports[phase] = DateTimeOffset.UtcNow;
        wake.Set();
    }

    private void WriteSnapshot(string phase, DateTimeOffset requestedAt)
    {
        try
        {
            Directory.CreateDirectory(reportDir);
            // One bounded report per phase; no source contents, paths or config values.
            string output = Path.Combine(reportDir, "sco-" + phase + ".json");
            string temp = output + ".tmp";
            object report = BuildReport(phase, requestedAt);
            Volatile.Write(ref latestReport, report);
            File.WriteAllText(temp, JsonSerializer.Serialize(report, new JsonSerializerOptions { WriteIndented = true }));
            File.Move(temp, output, true);
            reportWrites++;
        }
        catch { reportFailures++; }
    }

    internal void Stop()
    {
        enabled = false;
        dependencies?.Stop();
        staticRuntime?.Stop();
        stopping = true;
        work.Close();
        wake.Set();
        ReleaseStandaloneSource();
        if (active == this) active = null;
        try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

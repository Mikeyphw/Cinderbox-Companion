using System.Diagnostics;
using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// PureBinarySave owns its save format, preloader, location index and snapshots.
// Consume exact metrics and cache lifecycle evidence, not live save objects.
// No serializer, save file, foreign settings or lifecycle is mutated.
internal sealed class SvoRuntime
{
    internal static readonly Guid PbsMvid = new("1ef591eb-b3d4-4ff2-b88c-117a536f8b80");
    private const BindingFlags Static = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly IModHelper helper;
    private readonly QualificationWriter writer;
    private readonly Assembly? pbs;
    private readonly List<(string Name, Func<object> Read)> metrics = [];
    private readonly List<(string Name, MethodInfo Read)> settings = [];
    private readonly FieldInfo? configField;
    private readonly Func<bool>? finished;
    private readonly Func<bool>? preloadReady;
    private readonly Func<int>? preloadCount;
    private readonly object[] ownership;
    private readonly string reason;
    private readonly List<object> loads = [];
    private readonly List<object> stages = [];
    private long start, readyAt;
    private int epoch, refusals, failures, attempts;
    private bool loading, secondSubscribed;
    private long invalidationEvents, invalidatedAssets, invalidationGeneration;
    private long loadInvalidationStart;
    private readonly SvoInteropRuntime? interop;
    private SvoSerializerWarmup? serializerWarmup;
    private SvoXmlReaderRuntime? xmlReader;
    private SvoSnapshotFence? snapshotFence;
    private SvoWorldRuntime? worldRuntime;
    private Func<bool>? finalSnapshotRestored, mapSnapshotRestored;
    private double priorTotal;
    private static readonly string[] ReadMetrics =
    [
        "LastLoadTotalDurationMs", "LastLoadDiskIoMs", "LastLoadDecompressionMs", "LastLoadDeserializationMs",
        "LastLoadUsedVanillaXml", "LastLoadBasicInfoTotalMs", "LastLoadDispatchDelayMs", "LastLoadBasicInfoPropagationMs",
        "LastLoadFarmTypeLoadMs", "LastLoadSetupYieldMs", "LastLoadTaskSyncWaitMs", "LastLoadBasicInfoSyncMs",
        "LastLoadWorldLocationsInitMs", "LastLoadLocationCount", "LastCpBasicInfoMs", "LastCpLocationsMs",
        "LastCpLoadedMs", "LastLoadWorldRebuildMs", "LastLoadPostLoadTotalMs", "LastLoadWorldFinalizationMs",
        "LastLoadSetGraphicsMs", "LastLoadFixProblemsMs", "LastLoadDoMorningStuffMs", "LastLoadAddNpcMs",
        "LastLoadPlayerEntryResetMs", "LastLoadSaveLoadedEventMs", "LastLoadScreenFadeMs", "LastLoadMenuWaitMs",
        "LastLoadPlayerImmobilizedMs", "LastLoadPostLoadTickCount", "LastLoadUninstrumentedOverheadMs",
        "LastLoadDeferredTileSheetMapCount", "LastLoadDeferredMapCount"
    ];
    private static readonly string[] ReadSettings =
    [
        "UseVanillaXmlLoader", "EnableCpTurbo", "EnableCpAotCache", "EnableCpBatching", "EnableFinalAssetCache",
        "EnableMapPrewarming", "EnableMapSnapshotCache", "EnableLazyTileSheets", "EnableFastLocationLookup",
        "EnableSpeculativePreload", "EnableDetailedProfiling", "EnablePureDiskMode", "EnableDeferredXmlMirroring",
        "MobileCompatibilityMode", "EnableHoverPreload"
    ];

    private SvoRuntime(IModHelper helper, Assembly? pbs, string reason, SvoInteropRuntime? interop)
    {
        this.helper = helper; this.pbs = pbs; this.reason = reason; this.interop = interop;
        writer = new QualificationWriter(Path.Combine(helper.DirectoryPath, "qualification", "svo-latest.json"),
            _ => Interlocked.Increment(ref failures));
        ownership = CaptureOwnership(pbs);
        if (pbs?.ManifestModule.ModuleVersionId == PbsMvid)
        {
            try
            {
                var benchmark = pbs.GetType("PureBinarySave.Diagnostics.SaveBenchmark", true)!;
                var patcher = pbs.GetType("PureBinarySave.Patches.SaveGamePatcher", true)!;
                foreach (string name in ReadMetrics)
                {
                    var getter = benchmark.GetProperty(name, Static)?.GetMethod;
                    if (getter == null || !getter.IsStatic || getter.GetParameters().Length != 0) { refusals++; continue; }
                    // Prepared typed delegates avoid MethodInfo.Invoke for phase
                    // snapshots. PBS's own JIT prewarmer remains sole owner.
                    if (getter.ReturnType == typeof(double))
                    {
                        var read = getter.CreateDelegate<Func<double>>();
                        metrics.Add((name, () => read()));
                    }
                    else if (getter.ReturnType == typeof(int))
                    {
                        var read = getter.CreateDelegate<Func<int>>();
                        metrics.Add((name, () => read()));
                    }
                    else if (getter.ReturnType == typeof(bool))
                    {
                        var read = getter.CreateDelegate<Func<bool>>();
                        metrics.Add((name, () => read()));
                    }
                    else refusals++;
                }
                var final = pbs.GetType("PureBinarySave.Core.FinalAssetSnapshotCache", true)!
                    .GetProperty("IsSnapshotRestored", Static)?.GetMethod;
                var map = pbs.GetType("PureBinarySave.Core.MapSnapshotCache", true)!
                    .GetProperty("IsRestoredForCurrentLoad", Static)?.GetMethod;
                if (final?.ReturnType == typeof(bool) && final.IsStatic) finalSnapshotRestored = final.CreateDelegate<Func<bool>>();
                if (map?.ReturnType == typeof(bool) && map.IsStatic) mapSnapshotRestored = map.CreateDelegate<Func<bool>>();
                var preloader = pbs.GetType("PureBinarySave.Core.SpeculativePreloadEngine", true)!;
                var readyGetter = preloader.GetProperty("IsReady", Static)?.GetMethod;
                var countGetter = preloader.GetProperty("PreloadedCount", Static)?.GetMethod;
                if (readyGetter?.ReturnType == typeof(bool) && readyGetter.IsStatic)
                    preloadReady = readyGetter.CreateDelegate<Func<bool>>();
                if (countGetter?.ReturnType == typeof(int) && countGetter.IsStatic)
                    preloadCount = countGetter.CreateDelegate<Func<int>>();
                var completion = patcher.GetProperty("IsLoadEnumeratorFinished", Static)?.GetMethod;
                if (completion?.ReturnType == typeof(bool) && completion.IsStatic)
                    finished = completion.CreateDelegate<Func<bool>>();
                var field = patcher.GetField("_config", Static);
                if (field?.FieldType.FullName == "PureBinarySave.ModConfig")
                {
                    configField = field;
                    foreach (string name in ReadSettings)
                    {
                        var getter = field.FieldType.GetProperty(name)?.GetMethod;
                        if (getter?.ReturnType == typeof(bool) && !getter.IsStatic) settings.Add((name, getter));
                        else refusals++;
                    }
                }
            }
            catch { refusals++; }
        }
    }

    internal static bool ReserveAssetCache(IModHelper helper)
    {
        // A supported PBS config can be changed during the session; do not
        // grant a competing final cache merely because a flag is currently off.
        return helper.ModRegistry.IsLoaded("palmhacker13.PureBinarySave");
    }

    internal static SvoRuntime? Install(IModHelper helper, SvoInteropRuntime? interop, SvoSerializerRegistration? registration, bool optimize, bool warmupEnabled, out string reason)
    {
        reason = "PBS absent; native save path retained";
        if (!ReserveAssetCache(helper)) return null;
        try
        {
            var pbs = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "PureBinarySave");
            reason = pbs?.ManifestModule.ModuleVersionId == PbsMvid
                ? "qualified PBS 2.0.14; native ownership, phase delegates"
                : "unqualified PBS build; ownership inventory only";
            var r = new SvoRuntime(helper, pbs, reason, interop);
            if (optimize && pbs?.ManifestModule.ModuleVersionId == PbsMvid)
            {
                r.xmlReader = SvoXmlReaderRuntime.Install(pbs, registration);
                if (warmupEnabled) r.serializerWarmup = SvoSerializerWarmup.Install(helper, pbs, interop, registration, r.xmlReader);
                r.snapshotFence = SvoSnapshotFence.Install(pbs);
                r.worldRuntime = SvoWorldRuntime.Install();
            }
            helper.Events.Specialized.LoadStageChanged += r.OnStage;
            helper.Events.Content.AssetsInvalidated += r.OnInvalidated;
            helper.Events.GameLoop.ReturnedToTitle += r.OnTitle;
            return r;
        }
        catch { reason = "SVO unavailable; PBS ownership retained"; return null; }
    }

    private static object[] CaptureOwnership(Assembly? pbs)
    {
        if (pbs == null) return [];
        try
        {
            var result = new List<object>();
            foreach (var target in Harmony.GetAllPatchedMethods())
            {
                var info = Harmony.GetPatchInfo(target);
                if (info == null) continue;
                var all = info.Prefixes.Concat(info.Postfixes).Concat(info.Transpilers).Concat(info.Finalizers).ToArray();
                if (!all.Any(p => p.PatchMethod.DeclaringType?.Assembly == pbs)) continue;
                result.Add(new { target = target.DeclaringType?.FullName + "." + target.Name,
                    pbs = all.Where(p => p.PatchMethod.DeclaringType?.Assembly == pbs)
                        .Select(p => p.PatchMethod.Name).Distinct().ToArray(),
                    otherOwners = all.Where(p => p.PatchMethod.DeclaringType?.Assembly != pbs)
                        .Select(p => p.owner).Distinct().ToArray() });
                if (result.Count >= 96) break;
            }
            return result.ToArray();
        }
        catch { return []; }
    }

    private Dictionary<string, object> Read()
    {
        var values = new Dictionary<string, object>(StringComparer.Ordinal);
        foreach (var metric in metrics)
        {
            try
            {
                object value = metric.Read();
                if (value is double d && (!double.IsFinite(d) || d < 0)) continue;
                values[metric.Name] = value;
            }
            catch { failures++; }
        }
        return values;
    }
    private Dictionary<string, bool> Settings()
    {
        var result = new Dictionary<string, bool>(StringComparer.Ordinal);
        try
        {
            var config = configField?.GetValue(null);
            if (config != null)
                foreach (var setting in settings)
                    if (setting.Read.Invoke(config, null) is bool value) result[setting.Name] = value;
        }
        catch { failures++; }
        return result;
    }
    private static double Total(Dictionary<string, object> values) =>
        values.TryGetValue("LastLoadTotalDurationMs", out var v) && v is double d ? d : 0;

    private void OnStage(object? sender, LoadStageChangedEventArgs e)
    {
        string stage = e.NewStage.ToString();
        if (stage == "SaveParsed")
        {
            serializerWarmup?.SuspendForLoad();
            StopReportTick();
            epoch++; start = Stopwatch.GetTimestamp(); readyAt = 0; attempts = 0;
            loadInvalidationStart = Interlocked.Read(ref invalidationGeneration);
            priorTotal = metrics.FirstOrDefault(m => m.Name == "LastLoadTotalDurationMs").Read?.Invoke() is double d ? d : 0; loading = true; stages.Clear();
        }
        if (!loading) return;
        if (stages.Count < 32) stages.Add(new { stage, elapsedMs = Stopwatch.GetElapsedTime(start).TotalMilliseconds });
        if (stage == "Ready")
        {
            readyAt = Stopwatch.GetTimestamp();
            if (!secondSubscribed) { helper.Events.GameLoop.OneSecondUpdateTicked += OnSecond; secondSubscribed = true; }
        }
    }
    private void OnSecond(object? sender, OneSecondUpdateTickedEventArgs e)
    {
        if (!loading || readyAt == 0) return;
        try
        {
            var values = Read();
            bool complete = finished?.Invoke() == true && Total(values) > 0 && Total(values) != priorTotal;
            if (!complete && ++attempts < 15) return;
            loading = false;
            StopReportTick();
            if (loads.Count >= 16) loads.RemoveAt(0);
            // Do not attribute the previous load's benchmark to this load.
            loads.Add(new { epoch, complete, stageOrigin = "SaveParsed", stages = stages.ToArray(),
                pbs = complete ? values : null, settings = Settings(), invalidationStart = loadInvalidationStart,
                invalidationEnd = Interlocked.Read(ref invalidationGeneration), snapshot = SnapshotStatus() });
            writer.Enqueue(Report());
        }
        catch { loading = false; StopReportTick(); failures++; }
    }
    private void OnInvalidated(object? sender, AssetsInvalidatedEventArgs e)
    {
        Interlocked.Increment(ref invalidationEvents);
        Interlocked.Add(ref invalidatedAssets, e.Names.Count);
        Interlocked.Increment(ref invalidationGeneration);
        if (e.Names.Count > 0) snapshotFence?.Invalidate();
    }
    private void StopReportTick()
    {
        if (secondSubscribed) { helper.Events.GameLoop.OneSecondUpdateTicked -= OnSecond; secondSubscribed = false; }
    }
    private void OnTitle(object? sender, ReturnedToTitleEventArgs e) { loading = false; StopReportTick(); }

    private object SnapshotStatus()
    {
        try { return new { finalRestored = finalSnapshotRestored?.Invoke(), mapRestored = mapSnapshotRestored?.Invoke() }; }
        catch { return new { finalRestored = (bool?)null, mapRestored = (bool?)null }; }
    }
    private object PreloadStatus()
    {
        try { return new { ready = preloadReady?.Invoke(), count = preloadCount?.Invoke() }; }
        catch { return new { ready = (bool?)null, count = (int?)null }; }
    }

    internal object Report() => new { reason, mvid = pbs?.ManifestModule.ModuleVersionId.ToString(),
        ownership, interop = interop?.Report(), preload = PreloadStatus(), serializerWarmup = serializerWarmup?.Report(), xmlReader = xmlReader?.Report(), snapshot = SnapshotStatus(), snapshotFence = snapshotFence?.Report(), worldReconstruction = worldRuntime?.Report(), snapshotInvalidation = new {
            generation = Interlocked.Read(ref invalidationGeneration), events = Interlocked.Read(ref invalidationEvents),
            assets = Interlocked.Read(ref invalidatedAssets) }, assetCachePolicy = "PBS reserved for whole session", delegateCount = metrics.Count,
        refusals, failures, loads = loads.ToArray() };
    internal void Stop()
    {
        serializerWarmup?.Stop();
        xmlReader?.Stop();
        snapshotFence?.Stop();
        worldRuntime?.Stop();
        helper.Events.Specialized.LoadStageChanged -= OnStage;
        helper.Events.Content.AssetsInvalidated -= OnInvalidated;
        StopReportTick();
        helper.Events.GameLoop.ReturnedToTitle -= OnTitle;
    }
}

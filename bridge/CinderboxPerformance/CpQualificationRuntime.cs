using System.Diagnostics;
using System.Reflection;
using System.Runtime.InteropServices;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// Passive, opt-in qualification only; never requests, reloads or edits assets or saves.
internal sealed class CpQualificationRuntime
{
    private readonly IModHelper helper;
    private readonly IMonitor monitor;
    private readonly PerformanceConfig requested;
    private readonly Func<object> adapters;
    private readonly string path, runId;
    private readonly long started = Stopwatch.GetTimestamp();
    private readonly long initialAllocated = GC.GetTotalAllocatedBytes(false);
    private readonly int[] initialCollections = [GC.CollectionCount(0), GC.CollectionCount(1), GC.CollectionCount(2)];
    private readonly double? initialCpu = CpuMs();
    private readonly QualificationHistogram frames = new(), warpFrames = new();
    private readonly QualificationTrace trace = new();
    private readonly List<object> stages = [];
    private long lastFrame, parsedAt, launchedAt, loadedAt, completeAt, warps, peakHeap, initialHeap;
    private double? parsedToReadyMs;
    private string? invalidReason;
    private bool pendingWarp, world, stopped;
    private long saveLoads;
    private string modIdentity = "", workload = "unknown";
    private Dictionary<string, string> targetPacks = new();
    private object? launchAdapters;
    private string? lastCheckpoint;
    private int failures;

    internal CpQualificationRuntime(IModHelper helper, IMonitor monitor, PerformanceConfig config, Func<object> adapters)
    {
        this.helper = helper; this.monitor = monitor; this.adapters = adapters; requested = config.Copy();
        requested.QualificationCacheState = PerformanceConfig.CacheState(requested.QualificationCacheState);
        requested.QualificationRoute = PerformanceConfig.Route(requested.QualificationRoute);
        runId = DateTime.UtcNow.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N")[..8];
        path = Path.Combine(helper.DirectoryPath, "qualification", "cp07-" + runId + ".json");
        initialHeap = peakHeap = GC.GetTotalMemory(false);
        var events = helper.Events;
        events.Specialized.LoadStageChanged += OnStage;
        events.GameLoop.SaveLoaded += OnSaveLoaded;
        events.GameLoop.ReturnedToTitle += OnReturned;
        events.GameLoop.OneSecondUpdateTicked += OnSecond;
        events.Display.Rendered += OnRendered;
        events.Player.Warped += OnWarp;
        events.Content.AssetReady += OnAssetReady;
        events.Content.AssetsInvalidated += OnInvalidated;
    }

    internal void Launched()
    {
        try
        {
            launchedAt = Stopwatch.GetTimestamp();
            var mods = helper.ModRegistry.GetAll().Select(m => (id: m.Manifest.UniqueID, version: m.Manifest.Version.ToString())).ToArray();
            modIdentity = QualificationTrace.Fingerprint(mods.Select(m => m.id.ToUpperInvariant() + "\0" + m.version));
            var ids = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "Rafseazz.RSVCP", "Lemurkat.EastScarp", "Lemurkat.EastScarpNPCs" };
            targetPacks = mods.Where(m => ids.Contains(m.id)).ToDictionary(m => m.id, m => m.version, StringComparer.OrdinalIgnoreCase);
            bool rsv = targetPacks.ContainsKey("Rafseazz.RSVCP");
            bool east = targetPacks.ContainsKey("Lemurkat.EastScarp") && targetPacks.ContainsKey("Lemurkat.EastScarpNPCs");
            bool partialEast = targetPacks.ContainsKey("Lemurkat.EastScarp") != targetPacks.ContainsKey("Lemurkat.EastScarpNPCs");
            workload = partialEast ? "incomplete-east-scarp" : rsv && east ? "both" : rsv ? "ridgeside" : east ? "east-scarp" : "neither";
            launchAdapters = adapters();
            Checkpoint("game-launched");
        }
        catch (Exception ex) { Failure(ex); }
    }

    internal string Status => stopped ? "Capture ended. Restart to start another run." :
        lastCheckpoint == null ? "Capture enabled; waiting for first checkpoint." : $"Capture {workload}: {lastCheckpoint}. Reports in qualification/.";

    internal void MarkChanged(string reason)
    { invalidReason ??= reason; }

    private static double Elapsed(long from, long to) => (to-from)*1000d/Stopwatch.Frequency;
    private static double? CpuMs()
    {
        try { using var process = Process.GetCurrentProcess(); return process.TotalProcessorTime.TotalMilliseconds; }
        catch { return null; }
    }
    private static long? RssBytes()
    {
        try
        {
            using var process = Process.GetCurrentProcess();
            long bytes = process.WorkingSet64;
            return bytes > 0 ? bytes : null;
        }
        catch { return null; }
    }
    private void OnStage(object? sender, LoadStageChangedEventArgs e)
    {
        if (stopped) return;
        long now = Stopwatch.GetTimestamp();
        string stage = e.NewStage.ToString();
        if (stage == "SaveParsed") parsedAt = now;
        if (stage == "Ready" && parsedAt != 0) parsedToReadyMs = Elapsed(parsedAt, now);
        if (stages.Count < 128) stages.Add(new { stage, atMs = Math.Round(Elapsed(started, now), 3) });
    }
    private void OnSaveLoaded(object? sender, SaveLoadedEventArgs e)
    {
        if (stopped) return;
        saveLoads++;
        if (saveLoads > 1) MarkChanged("multiple save loads in one run");
        loadedAt = Stopwatch.GetTimestamp(); lastFrame = 0; world = true;
        Checkpoint("save-loaded");
    }
    private void OnRendered(object? sender, RenderedEventArgs e)
    {
        if (stopped || !world || !Context.IsWorldReady) { lastFrame = 0; pendingWarp = false; return; }
        long now = Stopwatch.GetTimestamp();
        if (lastFrame != 0)
        {
            double delta = Elapsed(lastFrame, now);
            frames.Record(delta);
            if (pendingWarp) warpFrames.Record(delta);
        }
        pendingWarp = false; lastFrame = now;
    }
    private void OnWarp(object? sender, WarpedEventArgs e)
    {
        if (!stopped && world && e.IsLocalPlayer) { warps++; pendingWarp = true; }
    }
    private void OnSecond(object? sender, OneSecondUpdateTickedEventArgs e)
    { if (!stopped) peakHeap = Math.Max(peakHeap, GC.GetTotalMemory(false)); }
    private void OnAssetReady(object? sender, AssetReadyEventArgs e)
    { if (!stopped) trace.Ready(e.Name.Name); }
    private void OnInvalidated(object? sender, AssetsInvalidatedEventArgs e)
    { if (!stopped) trace.Invalidated(e.Names.Count); }
    private void OnReturned(object? sender, ReturnedToTitleEventArgs e)
    {
        if (stopped || loadedAt == 0) return;
        world = false; completeAt = Stopwatch.GetTimestamp();
        Checkpoint("returned-to-title");
        Stop();
    }
    private void Failure(Exception ex)
    {
        failures++;
        invalidReason ??= "capture error: " + ex.GetType().Name;
        monitor.Log("CP07 qualification: " + ex.GetType().Name, LogLevel.Warn);
    }
    private void Checkpoint(string checkpoint)
    {
        try
        {
            long now = Stopwatch.GetTimestamp();
            long heap = GC.GetTotalMemory(false);
            peakHeap = Math.Max(peakHeap, heap);
            double? cpu = CpuMs();
            QualificationFiles.Write(path, new
            {
                schema = 1, kind = "cp07-device", runId, checkpoint,
                complete = checkpoint == "returned-to-title" && saveLoads == 1,
                invalidReason, failures, workload, targetPacks, modIdentity,
                platform = new { os = Environment.OSVersion.VersionString, architecture = RuntimeInformation.ProcessArchitecture.ToString(),
                    processors = Environment.ProcessorCount, runtime = Environment.Version.ToString(),
                    smapiMvid = typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId,
                    cpMvid = AppDomain.CurrentDomain.GetAssemblies().FirstOrDefault(a => a.GetName().Name == "ContentPatcher")?.ManifestModule.ModuleVersionId },
                scenario = requested.Scenario(), requested, launchAdapters, finalAdapters = adapters(),
                elapsedMs = Math.Round(Elapsed(started, now), 3),
                entryToGameLaunchedMs = launchedAt == 0 ? (double?)null : Elapsed(started, launchedAt),
                parsedToReadyMs, saveLoads, stages, warps,
                playWindowMs = loadedAt == 0 ? (double?)null : Elapsed(loadedAt, completeAt == 0 ? now : completeAt),
                frames = frames.Report(), warpFrames = warpFrames.Report(), assets = trace.Report(),
                memory = new { initialHeap, heap, peakSampledHeap = peakHeap, rssBytes = RssBytes(),
                    allocatedBytes = GC.GetTotalAllocatedBytes(false)-initialAllocated,
                    collections = new[] { GC.CollectionCount(0)-initialCollections[0], GC.CollectionCount(1)-initialCollections[1], GC.CollectionCount(2)-initialCollections[2] },
                    cpuMs = cpu.HasValue && initialCpu.HasValue ? cpu.Value-initialCpu.Value : (double?)null }
            });
            lastCheckpoint = checkpoint;
            monitor.Log($"CP07 {checkpoint}: qualification/{Path.GetFileName(path)}", LogLevel.Info);
        }
        catch (Exception ex) { Failure(ex); }
    }
    internal void Stop()
    {
        if (stopped) return;
        stopped = true;
        var events = helper.Events;
        events.Specialized.LoadStageChanged -= OnStage;
        events.GameLoop.SaveLoaded -= OnSaveLoaded;
        events.GameLoop.ReturnedToTitle -= OnReturned;
        events.GameLoop.OneSecondUpdateTicked -= OnSecond;
        events.Display.Rendered -= OnRendered;
        events.Player.Warped -= OnWarp;
        events.Content.AssetReady -= OnAssetReady;
        events.Content.AssetsInvalidated -= OnInvalidated;
    }
}

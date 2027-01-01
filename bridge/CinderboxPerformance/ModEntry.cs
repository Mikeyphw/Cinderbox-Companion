using System.Diagnostics;
using System.Text.Json;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

public sealed class ModEntry : Mod
{
    private AdapterStatus[] status = [];
    private bool ready;
    private CpRuntime? cp;
    private ScoRuntime? sco;
    private string scoReason = "disabled";
    private CpEvaluation? evaluation;
    private CpAssetRuntime? assetCache;
    private CpVisualRuntime? visual;
    private CpIncludeRuntime? includes;
    private string includeReason = "disabled";
    private string visualReason = "not initialized";
    private string assetCacheReason = "not initialized";
    private string evaluationReason = "not initialized";
    private PerformanceConfig config = new();
    private string cpReason = "not initialized";
    private PerformanceConfig launchConfig = new();
    private string menuSaveStatus = "";
    private IGenericModConfigMenuApi? configMenu;
    private CpQualificationRuntime? qualification;
    private CpDetailedProfiler? detailed;
    private string detailedReason = "disabled";
    private string[] optimizerHints = [];
    private object? nativePerformance;
    private object? nativeCpStartup;
    private SvoRuntime? svo;
    private SvoInteropRuntime? svoInterop;
    private ScoResolutionRuntime? resolution;
    private ScoContextFastRuntime? contextFast;
    private ScoRawImageRuntime? rawImages;
    private SvoSerializerRegistration? serializerRegistration;
    private string svoReason = "disabled";
    private GcoRuntime? gco;
    private string gcoReason = "not initialized";
    private GcoReportWriter? gcoReports;
    private readonly GcoReportSchedule gcoSchedule = new();
    private readonly Stopwatch gcoClock = new();
    private Guid gcoSession;
    private bool gcoReportFailed;
    private string gcoReportStatus = "not initialized";

    public override void Entry(IModHelper helper)
    {
        config = helper.ReadConfig<PerformanceConfig>();
        svoInterop = SvoInteropRuntime.Install(config.SaveOptimizerInterop, config.NativeContentPatcherInterop);
        resolution = ScoResolutionRuntime.Install(helper, config.SmartContentOptimizer && config.SmartContentOptimizerReplay);
        contextFast = ScoContextFastRuntime.Install(config.SmartContentOptimizer && config.SmartContentOptimizerReplay);
        rawImages = ScoRawImageRuntime.Install(helper, config.SmartContentOptimizer && config.ContentPatcherTexturePatches);
        serializerRegistration = SvoSerializerRegistration.Install(config.SaveOptimizerInterop);
        // Qualify our overlapping CP targets before UltraSmooth's GameLaunched
        // registration; a failed early admission is retried on launch.
        if (svoInterop != null)
            evaluation = CpEvaluation.Install(helper, Monitor, config.ContentPatcherExpressions, config.ContentPatcherPatchEvaluation, out evaluationReason);
        // Install before CP first UpdateTicked, independently of version-pinned CP hooks.
        sco = ScoRuntime.Install(helper, config.SmartContentOptimizer, config.SmartContentOptimizerReplay, out scoReason);
        if (sco != null)
        {
            helper.Events.GameLoop.UpdateTicked += OnScoStartupTick;
            helper.Events.GameLoop.SaveLoaded += (_, _) => sco?.Snapshot("save-loaded");
            helper.Events.GameLoop.DayStarted += (_, _) => { sco?.BeginAnalysis(); sco?.Snapshot("day-started"); };
            helper.Events.Specialized.LoadStageChanged += (_, e) =>
            {
                if (e.NewStage.ToString() != "Ready") sco?.PauseAnalysis();
            };
            helper.Events.GameLoop.ReturnedToTitle += (_, _) => { sco?.PauseAnalysis(); sco?.Snapshot("returned-to-title"); };
            helper.ConsoleCommands.Add("cb_sco_status", "Write a Smart Content Optimizer analysis report.",
                (_, _) => sco?.Snapshot("manual"));
        }
        if (config.QualificationEnabled)
        {
            try { qualification = new CpQualificationRuntime(helper, Monitor, config, QualificationAdapters); }
            catch (Exception ex) { Monitor.Log("CP07 capture unavailable: " + ex.GetType().Name, LogLevel.Warn); }
        }
        helper.Events.GameLoop.GameLaunched += OnLaunched;
        helper.Events.GameLoop.UpdateTicking += OnFirstNativeCpTick;
        helper.ConsoleCommands.Add("cb_cp_status", "Report scoped Content Patcher timings and cache counters.", OnCpStatus);
        helper.ConsoleCommands.Add("cb_cp_mode", "Set Content Patcher mode: off, profile, replay. Replay is experimental and requires restart to affect initial load.", OnCpMode);
        helper.ConsoleCommands.Add("cb_cp_hot", "Enable or disable the session include cache: on|off.", OnCpHot);
        helper.ConsoleCommands.Add("cb_cp_eval", "Configure CP03/CP04: expressions|patches on|off; restart required.", OnCpEvaluation);
        helper.ConsoleCommands.Add("cb_cp_assets", "Enable eligible persistent patched-asset cache: on|off; restart required.", OnCpAssets);
        helper.ConsoleCommands.Add("cb_cp_visual", "Configure CP06: texture|map on|off; restart required.", OnCpVisual);
        helper.ConsoleCommands.Add("cb_cp_include", "Configure recursive include optimization: on|off; restart required.", OnCpInclude);
        helper.ConsoleCommands.Add("cb_cp_structure", "Configure CP11 lexical structure reuse: on|off; restart required.", OnCpStructure);
        helper.ConsoleCommands.Add("cb_cp_profile", "Write CP09 detailed profile snapshot.", OnDetailedProfile);
        helper.ConsoleCommands.Add("cb_gco_status", "Report G-Core runtime identity, independent hook admission and profiling counters.", OnGcoStatus);
        helper.ConsoleCommands.Add("cb_perf_status", "Report Cinderbox Performance adapter compatibility and CP state.", OnStatus);
        Monitor.Log("Cinderbox Performance initialized; CP adapter will be checked when the game launches.", LogLevel.Info);
    }

    private void OnFirstNativeCpTick(object? sender, UpdateTickingEventArgs e)
    {
        Helper.Events.GameLoop.UpdateTicking -= OnFirstNativeCpTick;
        svoInterop?.ReconcileNativeCp();
        nativeCpStartup = CpNativeContract.Capture(true);
        detailed?.InstallDeferredNativeCp();
    }

    private int scoTicks;
    private void OnScoStartupTick(object? sender, UpdateTickedEventArgs e)
    {
        if (++scoTicks < 2) return;
        Helper.Events.GameLoop.UpdateTicked -= OnScoStartupTick;
        sco?.Snapshot("post-initialization");
    }

    private void OnLaunched(object? sender, GameLaunchedEventArgs e)
    {
        // One-time active test defaults apply to the known source-mapped G-Core
        // versions, including upgrades from the earlier profiling-only alphas.
        var gcoManifest = Helper.ModRegistry.Get(GcoRuntime.ModId)?.Manifest;
        if (gcoManifest != null && string.Equals(gcoManifest.EntryDll, "StardewGCore.dll", StringComparison.OrdinalIgnoreCase) &&
            config.ActivateGcoDefaults(gcoManifest.Version.ToString()))
        {
            try { Helper.WriteConfig(config); }
            catch (Exception ex) { Monitor.Log("G-Core active settings could not be persisted: " + ex.GetType().Name, LogLevel.Warn); }
            Monitor.Log("GCO01–05 active test settings enabled; individual hooks remain subject to runtime checks.", LogLevel.Info);
        }
        launchConfig = config.Copy();
        try { nativePerformance = NativePerformanceInventory.Capture(); }
        catch { nativePerformance = null; }
        try
        {
            var versions = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            var hints = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var mod in Helper.ModRegistry.GetAll())
            {
                var manifest = mod.Manifest;
                versions[manifest.UniqueID] = manifest.Version.ToString();
                // Hints only: a detected package name does not establish hook ownership.
                foreach (string name in new[] { manifest.UniqueID, manifest.Name, manifest.EntryDll ?? "" })
                {
                    string normalized = new(name.Where(char.IsLetterOrDigit).Select(char.ToLowerInvariant).ToArray());
                    if (normalized.Contains("ultrasmooth", StringComparison.Ordinal))
                        hints.Add("ultrasmooth");
                    if (normalized.Contains("purebinarysave", StringComparison.Ordinal))
                        hints.Add("purebinarysave");
                }
            }
            status = Compatibility.Inspect(versions, hints);
            ready = true;
            CpMode selected = ParseMode(config.ContentPatcherMode);
            optimizerHints = hints.OrderBy(x => x, StringComparer.Ordinal).ToArray();
            // CP08: package hints do not establish ownership of unrelated hooks.
            // PureBinarySave may replay complete assets outside CP leaf methods; reserve
            // CP05 until its snapshot cache can be positively coordinated.
            bool finalAssetOverlap = hints.Contains("purebinarysave") || SvoRuntime.ReserveAssetCache(Helper);
            // Hand off the one serializer hook to CP if admitted; otherwise SCO owns it.
            if (CpNativeOwnership.HasNativeFork())
            {
                sco?.Stop(); sco = null; scoReason = "native Content Patcher owns pack preparation";
                evaluation?.Stop(); evaluation = null;
                resolution?.Stop(); resolution = null;
                contextFast?.Stop(); contextFast = null;
                rawImages?.Stop(); rawImages = null;
            }
            sco?.ReleaseStandaloneSource();
            cp = CpRuntime.Install(Helper, Monitor, selected, config.ContentPatcherHotCache, config.ContentPatcherAdaptiveReplay, out cpReason);
            sco?.SetSourceAdapter(cp != null);
            evaluation ??= CpEvaluation.Install(Helper, Monitor, config.ContentPatcherExpressions, config.ContentPatcherPatchEvaluation, out evaluationReason);
            assetCache = CpAssetRuntime.Install(Helper, config.ContentPatcherAssetCache, finalAssetOverlap, out assetCacheReason);
            visual = CpVisualRuntime.Install(Helper, config.ContentPatcherTexturePatches, config.ContentPatcherMapPatches, out visualReason);
            sco?.InstallDependencies(Helper);
            resolution ??= ScoResolutionRuntime.Install(Helper, config.SmartContentOptimizer && config.SmartContentOptimizerReplay);
            contextFast ??= ScoContextFastRuntime.Install(config.SmartContentOptimizer && config.SmartContentOptimizerReplay);
            includes = CpIncludeRuntime.Install(Helper, Monitor, config.ContentPatcherIncludeOptimization, config.ContentPatcherIncludeStructure, config.SmartContentOptimizer && config.SmartContentOptimizerReplay, out includeReason);
            svoInterop ??= SvoInteropRuntime.Install(config.SaveOptimizerInterop, config.NativeContentPatcherInterop);
            serializerRegistration ??= SvoSerializerRegistration.Install(config.SaveOptimizerInterop);
            svo = SvoRuntime.Install(Helper, svoInterop, serializerRegistration, config.SaveOptimizerInterop, config.SerializerWarmupEnabled, out svoReason);
            Monitor.Log($"Compatibility inventory ready ({status.Length} adapters). CP: {cpReason}. Run cb_cp_status.", LogLevel.Info);
        }
        catch (Exception ex)
        {
            cp?.Stop(); cp = null;
            sco?.SetSourceAdapter(false);
            evaluation?.Stop(); evaluation = null;
            assetCache?.Stop(); assetCache = null;
            visual?.Stop(); visual = null;
            includes?.Stop(); includes = null;
            svo?.Stop(); svo = null;
            svoInterop?.Stop(); svoInterop = null;
            resolution?.Stop(); resolution = null;
            contextFast?.Stop(); contextFast = null;
            rawImages?.Stop(); rawImages = null;
            serializerRegistration?.Stop(); serializerRegistration = null;
            ready = false;
            status = [];
            Monitor.Log($"Performance compatibility inventory unavailable: {ex.GetType().Name}. No patches applied.", LogLevel.Warn);
        }
        try { gco = GcoRuntime.Install(Helper, Monitor, config, out gcoReason); }
        catch (Exception ex) { gcoReason = "G-Core unavailable: " + ex.GetType().Name; }
        if (gco != null) Monitor.Log("G-Core: " + gcoReason + ".", LogLevel.Info);
        StartGcoReports();
        if (config.GCoreProfiling || config.GCoreDispatchFilter || config.GCoreDispatchDelegates ||
            config.GCoreLitterCap || config.GCoreLitterSpatial || config.GCoreRoofCache)
            qualification?.MarkChanged("GCO instrumentation or experimental mutation requested; capture separately from CP baseline");
        // Registration is independent of CP admission: settings are available even if CP is absent or refused.
        if (config.DetailedProfilingEnabled)
        {
            try { detailed = CpDetailedProfiler.Install(Helper, Monitor, DetailedAdapters, out detailedReason); }
            catch (Exception ex) { detailedReason = "unavailable: " + ex.GetType().Name; }
        }
        if (config.DetailedProfilingEnabled) qualification?.MarkChanged("CP09 instrumentation enabled; use separate CP07 baseline runs");
        qualification?.Launched();
        sco?.Snapshot("game-launched");
        if (sco != null) qualification?.MarkChanged("SCO analysis enabled; separate from existing CP07 benchmark");
        RegisterConfigMenu();
    }

    private void OnStatus(string command, string[] args)
    {
        if (args.Length != 0)
        {
            Monitor.Log("Usage: cb_perf_status", LogLevel.Info);
            return;
        }
        if (!ready)
        {
            Monitor.Log("Performance inventory not ready. No patches are active.", LogLevel.Info);
            return;
        }
        // Single bounded, versioned read-only record usable through FINAL12 console/logs.
        var report = new
        {
            schema = 1,
            mode = cp == null && evaluation == null && assetCache == null && visual?.IsActive != true && includes?.AnyActive != true && sco?.IsActive != true ? "diagnostic" : "cp-supported",
            activeAdapters = cp?.IsActive == true || evaluation?.IsActive == true || assetCache?.IsActive == true || visual?.IsActive == true || includes?.AnyActive == true || sco?.IsActive == true ? 1 : 0,
            gcoReason, gcoActive = gco?.AnyActive == true, gco = gco?.Report(),
            contentPatcher = cp?.Report(),
            contentPatcherReason = cpReason, scoReason, sco = sco?.Report(),
            evaluation = evaluation?.Report(), evaluationReason,
            assetCache = assetCache?.Report(), assetCacheReason, visual = visual?.Report(), visualReason,
            optimizerHints, nativePerformance, nativeCpStartup, nativeCp = CpNativeContract.Capture(true), nativeCpInterop = svoInterop?.Report(), svoReason, svo = svo?.Report(), contextFast = contextFast?.Report(), rawImages = rawImages?.Report(), tokenResolution = resolution?.Report(), detailedReason, detailed = detailed?.Status(), includeReason, includes = includes?.Report(),
            adapters = status.Select(x => new { id = x.Id, state = x.State.ToString(), modId = x.ModId, version = x.Version, potentialConflicts = x.PotentialConflicts })
        };
        Monitor.Log("CBPERF_STATUS " + JsonSerializer.Serialize(report), LogLevel.Info);
    }
    private static CpMode ParseMode(string? value) => PerformanceConfig.ParseMode(value);

    private void RegisterConfigMenu()
    {
        if (configMenu != null) return;
        IGenericModConfigMenuApi? api = null;
        try
        {
            api = Helper.ModRegistry.GetApi<IGenericModConfigMenuApi>("spacechase0.GenericModConfigMenu");
            if (api == null) return;
            PerformanceMenu.Register(api, ModManifest, () => config, SaveMenuConfig, MenuStatus);
            configMenu = api;
        }
        catch (Exception ex)
        {
            // Optional integration must not disable or change the performance adapters.
            try { api?.Unregister(ModManifest); } catch { }
            Monitor.Log("Generic Mod Config Menu integration unavailable: " + ex.GetType().Name, LogLevel.Warn);
        }
    }

    private void SaveMenuConfig(PerformanceConfig requested)
    {
        try { Helper.WriteConfig(requested); }
        catch (Exception ex)
        {
            menuSaveStatus = "Could not save settings: " + ex.GetType().Name;
            Monitor.Log(menuSaveStatus, LogLevel.Warn);
            return;
        }
        if (!config.SameQualificationSettings(requested)) qualification?.MarkChanged("configuration changed during capture");
        config = requested.Copy();
        menuSaveStatus = "Settings saved.";
        // Only CP01/02 has an existing, guarded live switch. Never install/unpatch other adapters here.
        if (cp != null)
        {
            try
            {
                if (!cp.SetMode(ParseMode(config.ContentPatcherMode)))
                {
                    cp.SetMode(CpMode.Profile);
                    menuSaveStatus = "Settings saved; replay refused for this session (optimizer conflict).";
                }
                cp.SetHotCache(config.ContentPatcherHotCache);
            }
            catch (Exception ex)
            {
                menuSaveStatus = "Settings saved; live change failed: " + ex.GetType().Name + ". Restart required.";
                Monitor.Log(menuSaveStatus, LogLevel.Warn);
            }
        }
        Monitor.Log(menuSaveStatus + " CP03–CP12 hook changes require restart.", LogLevel.Info);
    }

    private string MenuStatus()
    {
        bool restart = !launchConfig.SameRestartOptions(config) || launchConfig.QualificationEnabled != config.QualificationEnabled ||
            PerformanceConfig.CacheState(launchConfig.QualificationCacheState) != PerformanceConfig.CacheState(config.QualificationCacheState) ||
            PerformanceConfig.Route(launchConfig.QualificationRoute) != PerformanceConfig.Route(config.QualificationRoute) ||
            (cp == null && ParseMode(config.ContentPatcherMode) != ParseMode(launchConfig.ContentPatcherMode));
        string json = cp?.CurrentMode.ToString() ?? "inactive";
        return $"Current session: JSON mode {json} ({cpReason}).\n" +
            $"CP03–04: {evaluation?.MenuStatus() ?? evaluationReason}.\nCP05: {assetCacheReason}.\nCP06: {visualReason}.\nCP10–11: {includeReason}.\n" +
            $"SCO: {scoReason}.\nG-Core: {gcoReason}. {gcoReportStatus}\n" +
            (restart ? "Restart Cinderbox to apply pending hook settings.\n" : "") + menuSaveStatus + "\nCP09: " + detailedReason + "\nCP07: " + (qualification?.Status ?? "Capture off (restart after enabling).");
    }

    // CP09 is observational: avoid re-inspecting Harmony at every checkpoint.
    // CP07 and the explicit status command still perform live ownership admission.
    private object DetailedAdapters() => new
    {
        scenario = config.Scenario(), mode = cp?.CurrentMode.ToString() ?? "Off",
        gcoReason,
        ownershipEvidence = "not-resampled; installed states and live counters only",
        cpReason, evaluationReason, assetCacheReason, visualReason, includeReason,
        optimizerHints, nativePerformance, nativeCpStartup, nativeCp = CpNativeContract.Capture(false), nativeCpInterop = svoInterop?.Report(), svoReason, svo = svo?.Report(), contextFast = contextFast?.Report(), rawImages = rawImages?.Report(), tokenResolution = resolution?.Report(), detailedReason,
        cpMetrics = cp?.Report(false), evaluationMetrics = evaluation?.Report(false),
        assetMetrics = assetCache?.Report(false), visualMetrics = visual?.Report(false), includeMetrics = includes?.Report(false)
    };

    private object QualificationAdapters() => new
    {
        scenario = config.Scenario(), mode = cp?.CurrentMode.ToString() ?? "Off",
        gcoReason, gcoActive = gco?.AnyActive == true, gco = gco?.Report(),
        expressions = evaluation?.GroupActive("condition-predicate", "token-join") == true,
        patchEvaluation = evaluation?.GroupActive("pending-index", "loader-filter") == true,
        includeOptimization = includes?.IsActive == true, includeAnyActive = includes?.AnyActive == true,
        includeStructure = includes?.StructureActive == true,
        adaptiveReplay = cp?.AdaptiveActive == true,
        assetCache = assetCache?.IsActive == true, texture = visual?.TextureActive == true, map = visual?.MapActive == true,
        cpReason, evaluationReason, assetCacheReason, visualReason,
        optimizerHints, nativePerformance, nativeCpStartup, nativeCp = CpNativeContract.Capture(true), nativeCpInterop = svoInterop?.Report(), svoReason, svo = svo?.Report(), contextFast = contextFast?.Report(), rawImages = rawImages?.Report(), tokenResolution = resolution?.Report(), detailedReason, includeReason, includeMetrics = includes?.Report(),
        cpMetrics = cp?.Report(), evaluationMetrics = evaluation?.Report(), assetMetrics = assetCache?.Report(), visualMetrics = visual?.Report()
    };

    // Android does not require a working SMAPI console. Inventory is exported
    // once even with profiling off; periodic gameplay capture is opt-in.
    private void StartGcoReports()
    {
        try
        {
            bool gcoCapture = launchConfig.GCoreProfiling || launchConfig.GCoreDispatchFilter ||
                launchConfig.GCoreDispatchDelegates || launchConfig.GCoreLitterCap ||
                launchConfig.GCoreLitterSpatial || launchConfig.GCoreRoofCache;
            if (!gcoCapture && Helper.ModRegistry.Get(GcoRuntime.ModId) == null)
            {
                gcoReportStatus = "No G-Core report needed.";
                return;
            }
            gcoSession = Guid.NewGuid();
            gcoClock.Restart();
            gcoReports = new(Helper.DirectoryPath);
            ExportGcoReport(false, "game-launched");
            if (!gcoCapture) return;
            Helper.Events.GameLoop.OneSecondUpdateTicked += OnGcoReportSecond;
            Helper.Events.GameLoop.SaveLoaded += OnGcoReportLoaded;
            Helper.Events.GameLoop.Saved += OnGcoReportSaved;
            Helper.Events.GameLoop.ReturnedToTitle += OnGcoReportTitle;
        }
        catch (Exception ex)
        {
            StopGcoReports();
            gcoReportStatus = "Automatic report unavailable: " + ex.GetType().Name;
            Monitor.Log("G-Core " + gcoReportStatus, LogLevel.Warn);
        }
    }

    private void OnGcoReportSecond(object? sender, OneSecondUpdateTickedEventArgs e)
    {
        if (gcoSchedule.PeriodicDue(gcoClock.Elapsed.TotalSeconds, Context.IsWorldReady))
            ExportGcoReport(true, "periodic");
    }

    private void OnGcoReportLoaded(object? sender, SaveLoadedEventArgs e)
    {
        gcoSchedule.WorldLoaded(gcoClock.Elapsed.TotalSeconds);
        ExportGcoReport(true, "save-loaded");
    }

    private void OnGcoReportSaved(object? sender, SavedEventArgs e)
    {
        if (!gcoSchedule.HasWorld) return;
        gcoSchedule.Attempted(gcoClock.Elapsed.TotalSeconds);
        ExportGcoReport(true, "saved");
    }

    private void OnGcoReportTitle(object? sender, ReturnedToTitleEventArgs e)
    {
        if (!gcoSchedule.WorldEnded()) return;
        gcoSchedule.Attempted(gcoClock.Elapsed.TotalSeconds);
        ExportGcoReport(true, "returned-to-title");
    }

    private void ExportGcoReport(bool profile, string checkpoint)
    {
        if (gcoReports == null) return;
        try
        {
            var snapshot = new
            {
                schema = 2,
                session = gcoSession,
                checkpoint,
                capturedUtc = DateTimeOffset.UtcNow,
                elapsedSessionSeconds = gcoClock.Elapsed.TotalSeconds,
                cumulativeSessionCounters = true,
                performanceVersion = ModManifest.Version.ToString(),
                reason = gcoReason,
                requested = new
                {
                    launchConfig.GCoreExperimentalAdmission, launchConfig.GCoreProfiling, launchConfig.GCoreDispatchFilter,
                    launchConfig.GCoreDispatchDelegates, launchConfig.GCoreLitterCap,
                    launchConfig.GCoreLitterSpatial, launchConfig.GCoreRoofCache
                },
                gco = gco?.Report()
            };
            if (gcoReports.TryWrite(profile, snapshot, out string? error))
            {
                gcoReportStatus = "Report: " + GcoReportWriter.Folder + "/" +
                    (profile ? GcoReportWriter.ProfileFile : GcoReportWriter.IdentityFile) + " (" + checkpoint + ").";
                if (gcoReportFailed) Monitor.Log("G-Core report export recovered.", LogLevel.Info);
                gcoReportFailed = false;
                return;
            }
            GcoReportError(error ?? "write failed");
        }
        catch (Exception ex) { GcoReportError(ex.GetType().Name); }
    }

    private void GcoReportError(string error)
    {
        gcoReportStatus = "Automatic report failed: " + error + ". Last successful report is retained.";
        if (!gcoReportFailed) Monitor.Log(gcoReportStatus, LogLevel.Warn);
        gcoReportFailed = true;
    }

    private void StopGcoReports()
    {
        Helper.Events.GameLoop.OneSecondUpdateTicked -= OnGcoReportSecond;
        Helper.Events.GameLoop.SaveLoaded -= OnGcoReportLoaded;
        Helper.Events.GameLoop.Saved -= OnGcoReportSaved;
        Helper.Events.GameLoop.ReturnedToTitle -= OnGcoReportTitle;
        gcoClock.Stop();
        gcoReports = null;
    }

    private void OnGcoStatus(string command, string[] args)
    {
        if (args.Length != 0) { Monitor.Log("Usage: cb_gco_status", LogLevel.Info); return; }
        try { Monitor.Log("CBPERF_GCO_STATUS " + JsonSerializer.Serialize(new { schema = 1, reason = gcoReason, gco = gco?.Report() }), LogLevel.Info); }
        catch (Exception ex) { Monitor.Log("G-Core inventory unavailable: " + ex.GetType().Name, LogLevel.Warn); }
    }

    private void OnCpStatus(string command, string[] args)
    {
        if (args.Length != 0) { Monitor.Log("Usage: cb_cp_status", LogLevel.Info); return; }
        Monitor.Log("CBPERF_CP_STATUS " + JsonSerializer.Serialize(new { schema = 1, reason = cpReason, optimizerHints, nativePerformance, nativeCpStartup, nativeCp = CpNativeContract.Capture(true), nativeCpInterop = svoInterop?.Report(), svoReason, svo = svo?.Report(), contextFast = contextFast?.Report(), rawImages = rawImages?.Report(), tokenResolution = resolution?.Report(), detailedReason, detailed = detailed?.Status(), includeReason, includes = includes?.Report(), metrics = cp?.Report(), evaluation = evaluation?.Report(), evaluationReason, assetCache = assetCache?.Report(), assetCacheReason, visual = visual?.Report(), visualReason }), LogLevel.Info);
    }

    private void OnCpStructure(string command, string[] args)
    {
        if (args.Length != 1 || args[0].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_structure on|off", LogLevel.Info); return; }
        var next = config.Copy();
        next.ContentPatcherIncludeStructure = args[0].Equals("on", StringComparison.OrdinalIgnoreCase);
        if (!next.SameQualificationSettings(config)) qualification?.MarkChanged("CP11 preference changed during capture");
        try { Helper.WriteConfig(next); config = next; }
        catch (Exception ex) { Monitor.Log("Could not persist CP11 preference: " + ex.GetType().Name, LogLevel.Warn); return; }
        Monitor.Log("CP11 preference saved; enable CP10 and restart Cinderbox to apply.", LogLevel.Info);
    }

    private void OnCpInclude(string command, string[] args)
    {
        if (args.Length != 1 || args[0].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_include on|off", LogLevel.Info); return; }
        bool enabled = args[0].Equals("on", StringComparison.OrdinalIgnoreCase);
        var next = config.Copy();
        next.ContentPatcherIncludeOptimization = enabled;
        try { Helper.WriteConfig(next); }
        catch (Exception ex) { Monitor.Log("Could not persist CP10 preference: " + ex.GetType().Name, LogLevel.Warn); return; }
        if (config.ContentPatcherIncludeOptimization != enabled) qualification?.MarkChanged("CP10 preference changed during capture");
        config = next;
        Monitor.Log("Recursive include optimization preference saved; restart Cinderbox to apply.", LogLevel.Info);
    }

    private void OnDetailedProfile(string command, string[] args)
    {
        if (args.Length != 0) { Monitor.Log("Usage: cb_cp_profile", LogLevel.Info); return; }
        if (detailed == null) { Monitor.Log("CP09: " + detailedReason + "; enable detailed profiling and restart.", LogLevel.Info); return; }
        detailed.Checkpoint("manual");
    }

    private void OnCpMode(string command, string[] args)
    {
        if (args.Length != 1 || args[0].ToLowerInvariant() is not ("off" or "profile" or "replay"))
        { Monitor.Log("Usage: cb_cp_mode off|profile|replay", LogLevel.Info); return; }
        CpMode requested = ParseMode(args[0]);
        if (cp != null && !cp.SetMode(requested))
        { Monitor.Log("Replay refused: potential overlapping optimizer or patched target.", LogLevel.Warn); return; }
        if (ParseMode(config.ContentPatcherMode) != requested) qualification?.MarkChanged("JSON mode changed during capture");
        config.ContentPatcherMode = requested.ToString();
        try { Helper.WriteConfig(config); }
        catch (Exception ex) { Monitor.Log("Could not persist CP mode: " + ex.GetType().Name, LogLevel.Warn); }
        Monitor.Log("CP mode requested: " + requested + "; restart to apply before initial pack load. Cache replay requires qualified hooks and settings.", LogLevel.Info);
    }

    private void OnCpHot(string command, string[] args)
    {
        if (args.Length != 1 || args[0].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_hot on|off", LogLevel.Info); return; }
        bool enabled = args[0].Equals("on", StringComparison.OrdinalIgnoreCase);
        if (config.ContentPatcherHotCache != enabled) qualification?.MarkChanged("hot cache changed during capture");
        config.ContentPatcherHotCache = enabled;
        cp?.SetHotCache(enabled);
        try { Helper.WriteConfig(config); }
        catch (Exception ex) { Monitor.Log("Could not persist CP hot cache preference: " + ex.GetType().Name, LogLevel.Warn); }
        Monitor.Log("CP include memory cache requested: " + (enabled ? "on (replay only)" : "off (disk replay only)"), LogLevel.Info);
    }

    private void OnCpEvaluation(string command, string[] args)
    {
        if (args.Length != 2 || args[0].ToLowerInvariant() is not ("expressions" or "patches") ||
            args[1].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_eval expressions|patches on|off", LogLevel.Info); return; }
        bool enabled = args[1].Equals("on", StringComparison.OrdinalIgnoreCase);
        qualification?.MarkChanged("evaluation console preference changed during capture");
        if (args[0].Equals("expressions", StringComparison.OrdinalIgnoreCase)) config.ContentPatcherExpressions = enabled;
        else config.ContentPatcherPatchEvaluation = enabled;
        try { Helper.WriteConfig(config); }
        catch (Exception ex) { Monitor.Log("Could not persist CP evaluation preference: " + ex.GetType().Name, LogLevel.Warn); }
        // On/off applies on next launch, never patch a running context update.
        Monitor.Log("CP evaluation preference saved; restart Cinderbox to apply.", LogLevel.Info);
    }

    private void OnCpAssets(string command, string[] args)
    {
        if (args.Length != 1 || args[0].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_assets on|off", LogLevel.Info); return; }
        qualification?.MarkChanged("asset console preference changed during capture");
        config.ContentPatcherAssetCache = args[0].Equals("on", StringComparison.OrdinalIgnoreCase);
        try { Helper.WriteConfig(config); }
        catch (Exception ex) { Monitor.Log("Could not persist asset cache preference: " + ex.GetType().Name, LogLevel.Warn); return; }
        Monitor.Log("Asset cache preference saved; restart Cinderbox to apply.", LogLevel.Info);
    }

    private void OnCpVisual(string command, string[] args)
    {
        if (args.Length != 2 || args[0].ToLowerInvariant() is not ("texture" or "map") ||
            args[1].ToLowerInvariant() is not ("on" or "off"))
        { Monitor.Log("Usage: cb_cp_visual texture|map on|off", LogLevel.Info); return; }
        bool enabled = args[1].Equals("on", StringComparison.OrdinalIgnoreCase);
        qualification?.MarkChanged("visual console preference changed during capture");
        if (args[0].Equals("texture", StringComparison.OrdinalIgnoreCase)) config.ContentPatcherTexturePatches = enabled;
        else config.ContentPatcherMapPatches = enabled;
        try { Helper.WriteConfig(config); }
        catch (Exception ex) { Monitor.Log("Could not persist visual preference: " + ex.GetType().Name, LogLevel.Warn); return; }
        Monitor.Log("CP visual preference saved; restart Cinderbox to apply.", LogLevel.Info);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            try { configMenu?.Unregister(ModManifest); } catch { }
            configMenu = null;
            StopGcoReports();
            gco?.Stop(); gco = null;
            Helper.Events.GameLoop.UpdateTicked -= OnScoStartupTick;
            Helper.Events.GameLoop.UpdateTicking -= OnFirstNativeCpTick;
            svoInterop?.Stop(); svoInterop = null;
            sco?.Stop(); sco = null;
            detailed?.Stop(); detailed = null;
            qualification?.Stop(); qualification = null;
            cp?.Stop(); evaluation?.Stop(); assetCache?.Stop(); visual?.Stop(); includes?.Stop();
        }
    }
}


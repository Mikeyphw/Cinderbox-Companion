using System.Collections;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// CP09 is opt-in and strictly observational. No generic method rewriting, no replacement
// delegates, no changes to event order, no asset requests, no per-call log or disk I/O.
internal sealed class CpDetailedProfiler
{
    internal const string Owner = "Mikeyphw.CinderboxPerformance.CP09.Observer";
    private const BindingFlags Instance = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
    private const string CpBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid CpMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpDetailedProfiler? active;
    private readonly IModHelper helper;
    private readonly IMonitor monitor;
    private readonly Func<object> adapters;
    private readonly Harmony harmony = new(Owner);
    private readonly CpProfileMetrics metrics = new(partitioned: true);
    // Separate per-load handler attribution avoids comparing cumulative
    // four-load sessions with single-load sessions.
    private CpProfileMetrics loadHandlers = new(partitioned: true);
    private int loadEpoch;
    private bool loadHandlerWindow;
    private readonly QualificationWriter writer;
    private readonly ConcurrentDictionary<MethodBase, Target> targets = new();
    private readonly List<string> coverage = [];
    private readonly QualificationTrace trace = new();
    private readonly string path;
    private PropertyInfo? packProperty, assetProperty, indexProperty;
    private readonly System.Runtime.CompilerServices.ConditionalWeakTable<object, PatchIdentity> patchIdentities = new();
    private sealed record PatchIdentity(string Pack, string Index);
    private PatchIdentity Identify(object patch) => new(
        Bound((packProperty!.GetValue(patch) as IContentPack)?.Manifest.UniqueID),
        indexProperty!.GetValue(patch) is int[] index ? Bound(string.Join(".", index.Take(16))) : "");
    private bool pending, pendingLoaded, stopped;
    private bool initialHandlers, deferredNativeCp;
    private readonly List<object> stages = [];
    private readonly long started = Stopwatch.GetTimestamp();
    private long failures;
    private const int HandlerLimit = 1024;
    private sealed record Target(string Phase, bool Patch, string Pack = "", string Method = "");
    [ThreadStatic] private static int includeDepth;
    [ThreadStatic] private static long childIncludeTicks;
    private readonly record struct Frame(CpDetailedProfiler Runtime, CpProfileKey Key, long Started,
        int IncludeDepth = 0, long PreviousChildTicks = 0, CpProfileMetrics? LoadHandlers = null);
    private object[]? cachedHooks;

    private CpDetailedProfiler(IModHelper helper, IMonitor monitor, Func<object> adapters)
    {
        this.helper = helper; this.monitor = monitor; this.adapters = adapters;
        path = Path.Combine(helper.DirectoryPath, "qualification", "cp09-" +
            DateTime.UtcNow.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N")[..8] + ".json");
        writer = new QualificationWriter(path, ex => { Interlocked.Increment(ref failures); monitor.Log("CP09 report unavailable: " + ex.GetType().Name, LogLevel.Warn); });
    }

    internal static CpDetailedProfiler? Install(IModHelper helper, IMonitor monitor, Func<object> adapters, out string reason)
    {
        if (active != null) { reason = "already installed"; return null; }
        var r = new CpDetailedProfiler(helper, monitor, adapters);
        try
        {
            active = r;
            if (CpNativeOwnership.HasNativeFork()) r.deferredNativeCp = true;
            else r.InstallCp();
            r.InstallWorld();
            helper.Events.GameLoop.UpdateTicked += r.OnInitialTick;
            helper.Events.Specialized.LoadStageChanged += r.OnStage;
            helper.Events.GameLoop.SaveLoaded += r.OnSaveLoaded;
            helper.Events.GameLoop.DayStarted += r.OnDay;
            helper.Events.GameLoop.OneSecondUpdateTicked += r.OnSecond;
            helper.Events.GameLoop.ReturnedToTitle += r.OnTitle;
            helper.Events.Content.AssetReady += r.OnAssetReady;
            helper.Events.Content.AssetsInvalidated += r.OnInvalidated;
            reason = "enabled; " + r.targets.Count + " initial observational hooks";
            return r;
        }
        catch { r.Stop(); reason = "installation refused"; return null; }
    }

    internal void InstallDeferredNativeCp()
    {
        if (!deferredNativeCp || stopped) return;
        deferredNativeCp = false;
        InstallCp();
    }

    private void InstallCp()
    {
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            bool upstream = cp?.ManifestModule.ModuleVersionId == CpMvid &&
                cp.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion == CpBuild;
            bool native = CpNativeContract.TryBind(AppDomain.CurrentDomain.GetAssemblies(), out var contract, out _) &&
                contract!.Assembly == cp && contract.SourceQualified && contract.TryTargets(out _, out _);
            if (!upstream && !native)
            { coverage.Add("CP methods: unqualified build/contract"); return; }
            if (native) coverage.Add("CP methods: native source-qualified read-only observation");
            const string prefix = "ContentPatcher.Framework.";
            var patch = cp.GetType(prefix + "Patches.Patch", true)!;
            packProperty = patch.GetProperty("ContentPack", Instance);
            assetProperty = patch.GetProperty("TargetAsset", Instance);
            indexProperty = patch.GetProperty("IndexPath", Instance);
            if (packProperty?.PropertyType != typeof(IContentPack) || assetProperty?.PropertyType != typeof(IAssetName) ||
                indexProperty?.PropertyType != typeof(int[]))
                throw new InvalidOperationException("patch attribution signature");
            AddCp(cp, prefix + "Patches.Patch", "UpdateContext", "patch-context", true);
            AddCp(cp, prefix + "Patches.EditDataPatch", "ApplyEdits", "data-edits", true);
            AddCp(cp, prefix + "Patches.EditMapPatch", "TryApplyMapPatch", "map-merge", true);
            AddCp(cp, prefix + "Patches.EditMapPatch", "ApplyWarps", "map-warps", true);
            AddCp(cp, prefix + "Patches.EditImagePatch", "LoadSourceImage", "image-source", true);
            AddCp(cp, prefix + "Patches.IncludePatch", "AttemptLoad", "include", true);
            AddCp(cp, prefix + "PatchManager", "OnAssetRequested", "asset-dispatch", false);
            AddCp(cp, prefix + "PatchManager", "UpdateContext", "context-update", false);
            AddCp(cp, prefix + "Conditions.Condition", "UpdateContext", "condition", false);
            AddCp(cp, prefix + "Conditions.TokenString", "TryGetTokenText", "token-text", false);
        }
        catch (Exception ex) { coverage.Add("CP methods: " + ex.GetType().Name); }
    }

    private void AddCp(Assembly cp, string type, string name, string phase, bool patch)
    {
        try
        {
            var methods = cp.GetType(type, true)!.GetMethods(Instance | BindingFlags.DeclaredOnly)
                .Where(m => m.Name == name && !m.IsStatic && !m.ContainsGenericParameters && !m.IsGenericMethod).ToArray();
            if (methods.Length != 1) { coverage.Add(phase + ": signature unavailable"); return; }
            if (CpNativeOwnership.HasNativeFork() &&
                (!CpNativeObserverShape.Matches(methods[0], phase) || Harmony.GetPatchInfo(methods[0])?.Owners.Any() == true))
            { Note(phase + ": native signature or existing owner refused"); return; }
            Add(methods[0], new Target(phase, patch), !patch && phase != "asset-dispatch");
        }
        catch (Exception ex) { coverage.Add(phase + ": " + ex.GetType().Name); }
    }

    private void InstallWorld()
    {
        // Passive non-generic game methods only; never patch the compiler-generated
        // save enumerator or generic content loaders. Refuse ambiguous overloads.
        var game = AppDomain.CurrentDomain.GetAssemblies().FirstOrDefault(a => a.GetName().Name == "Stardew Valley");
        if (game == null) { Note("world: game assembly unavailable"); return; }
        foreach (var (type, name, phase) in new[] {
            ("StardewValley.Game1", "loadForNewGame", "world-initialization"),
            ("StardewValley.GameLocation", "reloadMap", "location-reload"),
            ("StardewValley.Game1", "doMorningStuff", "morning-setup") })
        {
            try
            {
                var methods = game.GetType(type, true)!.GetMethods(Instance | BindingFlags.Static | BindingFlags.DeclaredOnly)
                    .Where(m => m.Name == name && !m.IsGenericMethod && !m.ContainsGenericParameters && m.GetMethodBody() != null).ToArray();
                if (methods.Length != 1) { Note(phase + ": signature unavailable"); continue; }
                Add(methods[0], new Target(phase, false), true);
            }
            catch (Exception ex) { Note(phase + ": " + ex.GetType().Name); }
        }
    }

    private bool PinnedSmapi()
    {
        var pin = typeof(CpDetailedProfiler).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
            .SingleOrDefault(a => a.Key == "CinderboxSmapiMvid")?.Value;
        return Guid.TryParse(pin, out var expected) && typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId == expected;
    }

    private void RefreshHandlers()
    {
        // Inspect the pinned SMAPI registration lists, but never patch generic ManagedEvent<T>
        // (Mono shares generic bodies). Instrument only concrete handler methods.
        try
        {
            if (!PinnedSmapi()) { Note("event handlers: unqualified SMAPI"); return; }
            var coreType = typeof(IModHelper).Assembly.GetType("StardewModdingAPI.Framework.SCore", true)!;
            var core = coreType.GetProperty("Instance", BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic)?.GetValue(null);
            var manager = coreType.GetField("EventManager", Instance)?.GetValue(core);
            if (manager == null) { Note("event manager unavailable"); return; }
            var candidates = new Dictionary<MethodBase, Target>();
            var ambiguous = new HashSet<MethodBase>();
            foreach (var (name, args) in new[] { ("SaveLoaded", typeof(SaveLoadedEventArgs)), ("DayStarted", typeof(DayStartedEventArgs)) })
            {
                var evt = manager.GetType().GetField(name, Instance)?.GetValue(manager);
                var handlers = evt?.GetType().GetField("Handlers", Instance)?.GetValue(evt);
                if (handlers is not IList list) { Note(name + ": registrations unavailable"); continue; }
                object?[] snapshot;
                lock (list) snapshot = list.Cast<object?>().Take(HandlerLimit + 1).ToArray();
                if (snapshot.Length > HandlerLimit) { Note(name + ": registration cap reached"); continue; }
                foreach (var item in snapshot)
                {
                    if (item == null) continue;
                    var type = item.GetType();
                    if (type.GetProperty("Handler", Instance)?.GetValue(item) is not Delegate handler ||
                        handler.GetInvocationList().Length != 1) continue;
                    var sourceProp = type.GetProperty("SourceMod", Instance);
                    var source = sourceProp?.GetValue(item);
                    var manifest = (source as IModInfo)?.Manifest;
                    if (manifest == null || manifest.UniqueID == "Mikeyphw.CinderboxPerformance") continue;
                    var method = handler.Method;
                    var parameters = method.GetParameters();
                    if (method.IsGenericMethod || method.ContainsGenericParameters || method.DeclaringType?.IsGenericType != false ||
                        method.IsAbstract || method.ReturnType != typeof(void) || parameters.Length != 2 ||
                        parameters[0].ParameterType != typeof(object) || parameters[1].ParameterType != args ||
                        method.GetMethodBody() == null) continue;
                    var candidate = new Target(name, false, Bound(manifest.UniqueID), Bound(method.DeclaringType.FullName + "." + method.Name));
                    if (candidates.TryGetValue(method, out var prior) && prior != candidate) ambiguous.Add(method);
                    else candidates[method] = candidate;
                }
            }
            // Reconcile registrations without touching them. Ambiguous shared methods are excluded.
            foreach (var entry in targets.ToArray())
                if (entry.Value.Phase is "SaveLoaded" or "DayStarted" &&
                    (!candidates.TryGetValue(entry.Key, out var current) || current != entry.Value || ambiguous.Contains(entry.Key)))
                    Remove(entry.Key);
            foreach (var entry in candidates)
                if (!ambiguous.Contains(entry.Key) && !targets.ContainsKey(entry.Key) && targets.Count < HandlerLimit)
                    Add(entry.Key, entry.Value, true);
            if (ambiguous.Count > 0) Note("ambiguous shared handler methods excluded");
            Note("registered concrete SaveLoaded/DayStarted methods sampled on initial tick and SaveParsed");
        }
        catch (Exception ex) { Note("event handler discovery: " + ex.GetType().Name); }
    }

    private void Note(string message)
    {
        if (coverage.Count < 96 && !coverage.Contains(message)) coverage.Add(message);
    }

    private void Add(MethodBase method, Target target, bool handler)
    {
        if (!targets.TryAdd(method, target)) return;
        cachedHooks = null;
        try
        {
            var pre = new HarmonyMethod(typeof(CpDetailedProfiler), handler ? nameof(EventPrefix) : nameof(Prefix)) { priority = Priority.First };
            var post = new HarmonyMethod(typeof(CpDetailedProfiler), nameof(Finalizer)) { priority = Priority.Last };
            harmony.Patch(method, prefix: pre, finalizer: post);
        }
        catch (Exception ex) { Remove(method); Note(target.Phase + ": hook refused " + ex.GetType().Name); }
    }

    private void Remove(MethodBase method)
    {
        targets.TryRemove(method, out _);
        cachedHooks = null;
        try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
    }

    private static string Bound(string? value) =>
        value == null ? "" : value.Length <= 256 ? value : value[..256];

    private static void Prefix(object __instance, MethodBase __originalMethod, object[] __args, out Frame? __state)
    {
        __state = null;
        var r = active;
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var t)) return;
        try
        {
            var identity = t.Patch ? r.patchIdentities.GetValue(__instance, r.Identify) : null;
            var asset = t.Patch ? (r.assetProperty!.GetValue(__instance) as IAssetName)?.Name :
                __args.Length > 0 && __args[0] is AssetRequestedEventArgs request ? request.Name.Name : "";

            var key = new CpProfileKey(t.Phase, identity?.Pack ?? "", identity?.Index ?? "", Bound(asset));
            if (t.Phase == "include")
            {
                __state = new Frame(r, key, Stopwatch.GetTimestamp(), ++includeDepth, childIncludeTicks);
                childIncludeTicks = 0;
            }
            else __state = new Frame(r, key, Stopwatch.GetTimestamp());
        }
        catch { Interlocked.Increment(ref r.failures); }
    }

    private static void EventPrefix(MethodBase __originalMethod, out Frame? __state)
    {
        __state = null;
        var r = active;
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var t)) return;
        __state = new Frame(r, new(t.Phase, t.Pack, t.Method, ""), Stopwatch.GetTimestamp(),
            LoadHandlers: r.loadHandlerWindow && (t.Phase is "SaveLoaded" or "DayStarted") ? r.loadHandlers : null);
    }

    private static Exception? Finalizer(Exception? __exception, Frame? __state)
    {
        if (__state is Frame f)
            try
            {
                long elapsed = Stopwatch.GetTimestamp() - f.Started;
                long self = elapsed;
                if (f.IncludeDepth > 0)
                {
                    self = Math.Max(0, elapsed - childIncludeTicks);
                    childIncludeTicks = f.PreviousChildTicks + elapsed;
                    includeDepth--;
                    if (includeDepth == 0) childIncludeTicks = 0;
                }
                f.Runtime.metrics.Record(f.Key, elapsed, __exception != null, self, f.IncludeDepth);
                f.LoadHandlers?.Record(f.Key, elapsed, __exception != null);
            }
            catch { Interlocked.Increment(ref f.Runtime.failures); }
        return __exception;
    }

    private void OnInitialTick(object? s, UpdateTickedEventArgs e)
    {
        helper.Events.GameLoop.UpdateTicked -= OnInitialTick;
        if (initialHandlers || stopped) return;
        initialHandlers = true;
        RefreshHandlers();
    }
    private void OnStage(object? s, LoadStageChangedEventArgs e)
    {
        string stage = e.NewStage.ToString();
        if (stages.Count < 128) stages.Add(new { stage, atMs = Math.Round(Stopwatch.GetElapsedTime(started).TotalMilliseconds, 3) });
        if (stage == "SaveParsed") { loadEpoch++; loadHandlerWindow = true; loadHandlers = new(partitioned: true); initialHandlers = true; RefreshHandlers(); Checkpoint("save-parsed"); }
        // The final ordinary-session report retains all stage timestamps.
        // Avoid copying and queuing the full report at intermediate load stages.
    }
    private void OnSaveLoaded(object? s, SaveLoadedEventArgs e) => pendingLoaded = true;
    private void OnDay(object? s, DayStartedEventArgs e) => pending = true;
    private void OnSecond(object? s, OneSecondUpdateTickedEventArgs e)
    { if (pending) { pending = pendingLoaded = false; loadHandlerWindow = false; Checkpoint("after-day-start"); }
      else if (pendingLoaded) { pendingLoaded = false; Checkpoint("save-loaded-handler"); } }
    private void OnTitle(object? s, ReturnedToTitleEventArgs e) => Checkpoint("returned-to-title");
    private void OnAssetReady(object? s, AssetReadyEventArgs e) => trace.Ready(e.Name.Name);
    private void OnInvalidated(object? s, AssetsInvalidatedEventArgs e) => trace.Invalidated(e.Names.Count);
    internal object Status() => new { hooks = targets.Count, failures, coverage = coverage.ToArray(), report = Path.GetFileName(path) };

    internal void Checkpoint(string checkpoint)
    {
        if (stopped) return;
        try
        {
            long captureStart = Stopwatch.GetTimestamp();
            var timingSnapshot = metrics.Capture();
            var loadHandlerSnapshot = loadHandlers.Capture();
            int epoch = loadEpoch;
            var assetSnapshot = trace.Capture();
            var stageSnapshot = stages.ToArray();
            var status = Status();
            var adapterSnapshot = adapters();
            var hookSnapshot = cachedHooks ??= targets.Select(t => (object)new { phase = t.Value.Phase, pack = t.Value.Pack,
                method = t.Key.DeclaringType?.FullName + "." + t.Key.Name }).ToArray();
            double captureMs = Math.Round(Stopwatch.GetElapsedTime(captureStart).TotalMilliseconds, 3);
            writer.Enqueue(() => new { schema = 1, kind = "cp09-detailed", checkpoint, status, captureMs,
                timings = timingSnapshot(), loadEpoch = epoch, loadHandlers = loadHandlerSnapshot(), stages = stageSnapshot, assetActivity = assetSnapshot(),
                adapters = adapterSnapshot, hooks = hookSnapshot });
            monitor.Log("CP09 " + checkpoint + " queued: qualification/" + Path.GetFileName(path), LogLevel.Info);
        }
        catch (Exception ex) { Interlocked.Increment(ref failures); monitor.Log("CP09 report unavailable: " + ex.GetType().Name, LogLevel.Warn); }
    }

    internal void Stop()
    {
        if (stopped) return;
        stopped = true;
        if (active == this) active = null;
        helper.Events.GameLoop.UpdateTicked -= OnInitialTick;
        helper.Events.Specialized.LoadStageChanged -= OnStage;
        helper.Events.GameLoop.SaveLoaded -= OnSaveLoaded;
        helper.Events.GameLoop.DayStarted -= OnDay;
        helper.Events.GameLoop.OneSecondUpdateTicked -= OnSecond;
        helper.Events.GameLoop.ReturnedToTitle -= OnTitle;
        helper.Events.Content.AssetReady -= OnAssetReady;
        helper.Events.Content.AssetsInvalidated -= OnInvalidated;
        foreach (var method in targets.Keys) Remove(method);
    }
}

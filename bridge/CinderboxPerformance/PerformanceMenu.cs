using StardewModdingAPI;

namespace CinderboxPerformance;

// Optional SMAPI API proxy: deliberately contains only the basic GMCM methods we use.
// No GenericModConfigMenu.dll or game graphics assemblies are linked or distributed.
public interface IGenericModConfigMenuApi
{
    void Register(IManifest mod, Action reset, Action save, bool titleScreenOnly = false);
    void Unregister(IManifest mod);
    void AddSectionTitle(IManifest mod, Func<string> text, Func<string>? tooltip = null);
    void AddParagraph(IManifest mod, Func<string> text);
    void AddBoolOption(IManifest mod, Func<bool> getValue, Action<bool> setValue, Func<string> name,
        Func<string>? tooltip = null, string? fieldId = null);
    void AddTextOption(IManifest mod, Func<string> getValue, Action<string> setValue, Func<string> name,
        Func<string>? tooltip = null, string[]? allowedValues = null,
        Func<string, string>? formatAllowedValue = null, string? fieldId = null);
}

internal static class PerformanceMenu
{
    internal static void Register(IGenericModConfigMenuApi api, IManifest manifest,
        Func<PerformanceConfig> get, Action<PerformanceConfig> save, Func<string> status)
    {
        // GMCM's ordinary option setters run in BeforeSave, not while editing widgets.
        // Stage a separate snapshot so reset and failed writes cannot mutate live settings.
        PerformanceConfig? draft = null;
        PerformanceConfig Read() => draft ?? get();
        PerformanceConfig Edit() => draft ??= get().Copy();
        api.Register(manifest, reset: () =>
        {
            draft = new PerformanceConfig();
            // Reset after the one-time activation restores the active preset;
            // explicit saved switch changes are otherwise preserved.
            if (get().GCoreActiveDefaultsApplied) draft.ActivateGcoDefaults("1.13.0");
        }, save: () =>
        {
            var next = Read().Copy();
            try { save(next); }
            finally { draft = null; }
        }, titleScreenOnly: false);

        void Section(string title) => api.AddSectionTitle(manifest, () => title);
        void Toggle(string id, string label, string tooltip, Func<PerformanceConfig, bool> getter, Action<PerformanceConfig, bool> setter) =>
            api.AddBoolOption(manifest, () => getter(Read()), value => setter(Edit(), value), () => label, () => tooltip, fieldId: id);

        api.AddParagraph(manifest, () => "Save here from the title screen or in-game. Restart Cinderbox to activate CP03–CP12 changes and to apply initial-load settings. All optimizations remain subject to compatibility checks.");
        Section("Content Patcher: profiling and JSON cache");
        api.AddTextOption(manifest,
            () => PerformanceConfig.ParseMode(Read().ContentPatcherMode).ToString(),
            value => Edit().ContentPatcherMode = PerformanceConfig.ParseMode(value).ToString(),
            () => "JSON mode",
            () => "Off = no JSON adapter; Profile = timings only; Replay = experimental persistent JSON cache. Applies on save if the adapter is already installed; restart for startup loads.",
            allowedValues: ["Off", "Profile", "Replay"], fieldId: nameof(PerformanceConfig.ContentPatcherMode));
        Toggle(nameof(PerformanceConfig.ContentPatcherHotCache), "Include memory cache",
            "Keep recently used include JSON in bounded memory. Active only in Replay mode; changes apply on save if the adapter is installed.",
            c => c.ContentPatcherHotCache, (c, v) => c.ContentPatcherHotCache = v);

        Toggle(nameof(PerformanceConfig.ContentPatcherAdaptiveReplay), "Adaptive include replay (CP12)",
            "Requires Replay and Include memory cache. Reuse qualified immutable token streams for repeated includes; restart required.",
            c => c.ContentPatcherAdaptiveReplay, (c, v) => c.ContentPatcherAdaptiveReplay = v);

        Section("Content Patcher: evaluation (restart required)");
        Toggle(nameof(PerformanceConfig.ContentPatcherExpressions), "Condition and token expressions",
            "CP03: optimize condition predicates and token joins.",
            c => c.ContentPatcherExpressions, (c, v) => c.ContentPatcherExpressions = v);
        Toggle(nameof(PerformanceConfig.ContentPatcherPatchEvaluation), "Patch evaluation",
            "CP04: optimize pending patch indexing and loader filtering.",
            c => c.ContentPatcherPatchEvaluation, (c, v) => c.ContentPatcherPatchEvaluation = v);

        Section("Content Patcher: assets (restart required)");
        Toggle(nameof(PerformanceConfig.ContentPatcherAssetCache), "Persistent patched-asset cache",
            "CP05: cache eligible static string dictionary edits; other assets use original behavior.",
            c => c.ContentPatcherAssetCache, (c, v) => c.ContentPatcherAssetCache = v);
        Toggle(nameof(PerformanceConfig.ContentPatcherTexturePatches), "Texture optimization",
            "CP06: avoid GPU readback for eligible fully opaque overlays.",
            c => c.ContentPatcherTexturePatches, (c, v) => c.ContentPatcherTexturePatches = v);
        Toggle(nameof(PerformanceConfig.ContentPatcherMapPatches), "Map optimization",
            "CP06: cache tilesheet path normalization and optimize valid warp checks.",
            c => c.ContentPatcherMapPatches, (c, v) => c.ContentPatcherMapPatches = v);

        Section("CP10 recursive includes (restart required)");
        Toggle(nameof(PerformanceConfig.ContentPatcherIncludeOptimization), "Optimize recursive include processing",
            "Reuse successful lexical splits and reflection metadata without caching resolved tokens or skipping validation.",
            c => c.ContentPatcherIncludeOptimization, (c, v) => c.ContentPatcherIncludeOptimization = v);

        Toggle(nameof(PerformanceConfig.ContentPatcherIncludeStructure), "Reuse Include lexical structure (CP11)",
            "Requires CP10 recursive includes. Reconstruct fresh lexer nodes from bounded session-only plans; restart required.",
            c => c.ContentPatcherIncludeStructure, (c, v) => c.ContentPatcherIncludeStructure = v);

        Section("SCO smart content analysis (restart required)");
        Toggle(nameof(PerformanceConfig.SmartContentOptimizer), "Analyze active Content Patcher packs",
            "Collect bounded source analysis and candidate metrics through virtual content packs. No semantic transforms are applied yet.",
            c => c.SmartContentOptimizer, (c, v) => c.SmartContentOptimizer = v);
        Toggle(nameof(PerformanceConfig.SmartContentOptimizerReplay), "Qualified compiled JSON replay",
            "Requires SCO and qualified serializer settings. Selects one native-qualified replay representation alongside CP Replay.",
            c => c.SmartContentOptimizerReplay, (c, v) => c.SmartContentOptimizerReplay = v);

        Section("Save optimizer (restart required)");
        Toggle(nameof(PerformanceConfig.SaveOptimizerInterop), "Coordinate save optimizer warmups",
            "For exact qualified UltraSmooth and PureBinarySave assemblies only, avoid duplicate optional warmups. Does not edit other mod settings or change saves.",
            c => c.SaveOptimizerInterop, (c, v) => c.SaveOptimizerInterop = v);

        Toggle(nameof(PerformanceConfig.SerializerWarmupEnabled), "Background serializer preparation",
            "Title-only bounded metadata, XML name-table and JIT preparation; independently disable without disabling save interoperability. Restart required.",
            c => c.SerializerWarmupEnabled, (c, v) => c.SerializerWarmupEnabled = v);

        Section("Stardew G-Core (experimental, restart required)");
        Toggle(nameof(PerformanceConfig.GCoreExperimentalAdmission), "Allow experimental G-Core patches",
            "Allow source-shaped candidates on 1.13.0 and 1.14.0 without a reviewed binary pin. A configured fingerprint mismatch always refuses mutation. Restart required.",
            c => c.GCoreExperimentalAdmission, (c, v) => c.GCoreExperimentalAdmission = v);
        Toggle(nameof(PerformanceConfig.GCoreProfiling), "Profile G-Core subsystems",
            "GCO01: record native method timings and allocations. Restart, play normally, then collect gco-reports/gco-profile.json from this mod folder. No console needed.",
            c => c.GCoreProfiling, (c, v) => c.GCoreProfiling = v);
        Toggle(nameof(PerformanceConfig.GCoreDispatchFilter), "Skip empty module hooks",
            "GCO02: preserve original module order and Guard behavior; requires reviewed fingerprint or experimental source-shape admission.",
            c => c.GCoreDispatchFilter, (c, v) => c.GCoreDispatchFilter = v);
        Toggle(nameof(PerformanceConfig.GCoreDispatchDelegates), "Reuse guarded module delegates",
            "GCO03: cache constant diagnostic labels and delegates; fall back when a binding is unsupported.",
            c => c.GCoreDispatchDelegates, (c, v) => c.GCoreDispatchDelegates = v);
        Toggle(nameof(PerformanceConfig.GCoreLitterCap), "Avoid generating discarded leaf litter",
            "GCO04: enforce the existing 5000-leaf limit without lowering density.",
            c => c.GCoreLitterCap, (c, v) => c.GCoreLitterCap = v);
        Toggle(nameof(PerformanceConfig.GCoreLitterSpatial), "Index visible leaf litter",
            "GCO04: select ordered nearby leaves, preserving native motion and rendering.",
            c => c.GCoreLitterSpatial, (c, v) => c.GCoreLitterSpatial = v);
        Toggle(nameof(PerformanceConfig.GCoreRoofCache), "Compact roof opacity cache",
            "GCO05: bounded bit-packed cache; content invalidation clears it. No graphics work on a worker thread.",
            c => c.GCoreRoofCache, (c, v) => c.GCoreRoofCache = v);
        api.AddParagraph(manifest, () => "Alpha.17 requests all patches on first detection of G-Core 1.13.0 or 1.14.0. These are experimental until device-qualified. Each hook still checks shape and ownership; disable the experimental switch to require a reviewed fingerprint. The startup identity is exported automatically to gco-reports/gco-identity.json.");

        Section("CP09 detailed profiling (restart required)");
        Toggle(nameof(PerformanceConfig.DetailedProfilingEnabled), "Record detailed loading profile",
            "Measure supported CP patch phases and registered save/day handlers. Reports are written after day start or on return to title.",
            c => c.DetailedProfilingEnabled, (c, v) => c.DetailedProfilingEnabled = v);

        Section("CP07 benchmark capture (restart required)");
        Toggle(nameof(PerformanceConfig.QualificationEnabled), "Record qualification run",
            "After restarting, load a save, follow a repeatable route, then return to title. A JSON report is saved in this mod's qualification folder.",
            c => c.QualificationEnabled, (c, v) => c.QualificationEnabled = v);
        api.AddTextOption(manifest, () => PerformanceConfig.CacheState(Read().QualificationCacheState),
            v => Edit().QualificationCacheState = PerformanceConfig.CacheState(v), () => "Cache condition",
            () => "Label only: Cold after manually clearing this mod's caches, Warm after a priming run. Does not delete files.",
            allowedValues: ["Unspecified", "Cold", "Warm"], fieldId: nameof(PerformanceConfig.QualificationCacheState));
        api.AddTextOption(manifest, () => PerformanceConfig.Route(Read().QualificationRoute),
            v => Edit().QualificationRoute = PerformanceConfig.Route(v), () => "Route identifier",
            () => "Use the same identifier for comparable runs (same save, route, duration and settings).",
            fieldId: nameof(PerformanceConfig.QualificationRoute));

        Section("Current session status");
        api.AddParagraph(manifest, status);
    }
}


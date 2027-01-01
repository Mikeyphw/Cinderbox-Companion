namespace CinderboxPerformance;

internal enum CpMode { Off, Profile, Replay }

public sealed class PerformanceConfig
{
    public string ContentPatcherMode { get; set; } = "Profile";
    public bool ContentPatcherHotCache { get; set; } = true;
    public bool ContentPatcherAdaptiveReplay { get; set; }
    public bool ContentPatcherExpressions { get; set; }
    public bool ContentPatcherPatchEvaluation { get; set; }
    public bool ContentPatcherAssetCache { get; set; }
    public bool ContentPatcherTexturePatches { get; set; }
    public bool ContentPatcherMapPatches { get; set; }

    public bool ContentPatcherIncludeOptimization { get; set; }
    public bool ContentPatcherIncludeStructure { get; set; }

    public bool SmartContentOptimizer { get; set; }
    public bool SmartContentOptimizerReplay { get; set; }

    public bool SaveOptimizerInterop { get; set; } = true;
    public bool SerializerWarmupEnabled { get; set; } = true;
    public bool NativeContentPatcherInterop { get; set; } = true;

    // Alpha.17 activates these switches once on detected supported G-Core.
    // Raw defaults remain inert for installs without G-Core and CP-only benchmarks.
    public bool GCoreActiveDefaultsApplied { get; set; }
    public bool GCoreExperimentalAdmission { get; set; } = true;
    public bool GCoreProfiling { get; set; }
    public bool GCoreDispatchFilter { get; set; }
    public bool GCoreDispatchDelegates { get; set; }
    public bool GCoreLitterCap { get; set; }
    public bool GCoreLitterSpatial { get; set; }
    public bool GCoreRoofCache { get; set; }
    public string GCoreApprovedFingerprint { get; set; } = "";

    public bool DetailedProfilingEnabled { get; set; }

    public bool QualificationEnabled { get; set; }
    public string QualificationCacheState { get; set; } = "Unspecified";
    public string QualificationRoute { get; set; } = "standard";

    internal bool ActivateGcoDefaults(string? version)
    {
        if (GCoreActiveDefaultsApplied || !GcoIdentity.ExperimentalVersion(version)) return false;
        GCoreActiveDefaultsApplied = true;
        GCoreProfiling = GCoreDispatchFilter = GCoreDispatchDelegates = GCoreLitterCap = GCoreLitterSpatial = GCoreRoofCache = true;
        return true;
    }

    internal static string CacheState(string? value) => value?.ToLowerInvariant() switch
    { "cold" => "Cold", "warm" => "Warm", _ => "Unspecified" };

    internal static string Route(string? value) => string.IsNullOrWhiteSpace(value) ? "standard" : value.Trim()[..Math.Min(value.Trim().Length, 64)];

    internal string Scenario()
    {
        if (GCoreProfiling || GCoreDispatchFilter || GCoreDispatchDelegates || GCoreLitterCap || GCoreLitterSpatial || GCoreRoofCache) return "custom";
        var mode = ParseMode(ContentPatcherMode);
        bool e = ContentPatcherExpressions, p = ContentPatcherPatchEvaluation, a = ContentPatcherAssetCache;
        bool t = ContentPatcherTexturePatches, m = ContentPatcherMapPatches;
        if (ContentPatcherAdaptiveReplay)
            return mode == CpMode.Replay && ContentPatcherHotCache && !ContentPatcherIncludeOptimization && !ContentPatcherIncludeStructure && !e && !p && !a && !t && !m ? "cp12" : "custom";
        if (ContentPatcherIncludeStructure)
            return ContentPatcherIncludeOptimization && mode == CpMode.Off && !e && !p && !a && !t && !m ? "cp11" : "custom";
        if (ContentPatcherIncludeOptimization)
            return mode == CpMode.Off && !e && !p && !a && !t && !m ? "cp10" : "custom";
        if (!e && !p && !a && !t && !m)
            return mode switch { CpMode.Off => "baseline", CpMode.Profile => "profile", _ => ContentPatcherHotCache ? "cp01-02" : "cp01-02-disk" };
        if (mode == CpMode.Off && e && p && !a && !t && !m) return "cp03-04";
        if (mode == CpMode.Off && !e && !p && a && !t && !m) return "cp05";
        if (mode == CpMode.Off && !e && !p && !a && t && m) return "cp06";
        if (mode == CpMode.Replay && ContentPatcherHotCache && e && p && a && t && m) return "combined";
        return "custom";
    }
    internal bool SameQualificationSettings(PerformanceConfig other) =>
        SameRestartOptions(other) && ParseMode(ContentPatcherMode) == ParseMode(other.ContentPatcherMode) &&
        ContentPatcherHotCache == other.ContentPatcherHotCache && QualificationEnabled == other.QualificationEnabled &&
        CacheState(QualificationCacheState) == CacheState(other.QualificationCacheState) &&
        Route(QualificationRoute) == Route(other.QualificationRoute);

    internal PerformanceConfig Copy() => (PerformanceConfig)MemberwiseClone();

    internal static CpMode ParseMode(string? value) => value?.ToLowerInvariant() switch
    {
        "off" => CpMode.Off,
        "replay" => CpMode.Replay,
        _ => CpMode.Profile
    };

    internal bool SameRestartOptions(PerformanceConfig other) =>
        GCoreExperimentalAdmission == other.GCoreExperimentalAdmission &&
        GCoreProfiling == other.GCoreProfiling && GCoreDispatchFilter == other.GCoreDispatchFilter &&
        GCoreDispatchDelegates == other.GCoreDispatchDelegates && GCoreLitterCap == other.GCoreLitterCap &&
        GCoreLitterSpatial == other.GCoreLitterSpatial && GCoreRoofCache == other.GCoreRoofCache &&
        string.Equals(GCoreApprovedFingerprint, other.GCoreApprovedFingerprint, StringComparison.OrdinalIgnoreCase) &&
        SmartContentOptimizer == other.SmartContentOptimizer && SmartContentOptimizerReplay == other.SmartContentOptimizerReplay &&
        SaveOptimizerInterop == other.SaveOptimizerInterop && SerializerWarmupEnabled == other.SerializerWarmupEnabled && NativeContentPatcherInterop == other.NativeContentPatcherInterop &&
        DetailedProfilingEnabled == other.DetailedProfilingEnabled &&
        ContentPatcherAdaptiveReplay == other.ContentPatcherAdaptiveReplay &&
        ContentPatcherIncludeOptimization == other.ContentPatcherIncludeOptimization &&
        ContentPatcherIncludeStructure == other.ContentPatcherIncludeStructure &&
        ContentPatcherExpressions == other.ContentPatcherExpressions &&
        ContentPatcherPatchEvaluation == other.ContentPatcherPatchEvaluation &&
        ContentPatcherAssetCache == other.ContentPatcherAssetCache &&
        ContentPatcherTexturePatches == other.ContentPatcherTexturePatches &&
        ContentPatcherMapPatches == other.ContentPatcherMapPatches;
}


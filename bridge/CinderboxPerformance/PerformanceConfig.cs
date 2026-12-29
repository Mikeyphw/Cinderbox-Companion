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

    internal PerformanceConfig Copy() => (PerformanceConfig)MemberwiseClone();

    internal static CpMode ParseMode(string? value) => value?.ToLowerInvariant() switch
    {
        "off" => CpMode.Off,
        "replay" => CpMode.Replay,
        _ => CpMode.Profile
    };

    internal bool SameRestartOptions(PerformanceConfig other) =>
        ContentPatcherExpressions == other.ContentPatcherExpressions &&
        ContentPatcherPatchEvaluation == other.ContentPatcherPatchEvaluation &&
        ContentPatcherAssetCache == other.ContentPatcherAssetCache &&
        ContentPatcherTexturePatches == other.ContentPatcherTexturePatches &&
        ContentPatcherMapPatches == other.ContentPatcherMapPatches;
}

namespace CinderboxPerformance;

// Immutable diagnostic contract. No executable adapters are admitted in PERF01.
public enum AdapterState { Missing, DetectedUnqualified, PotentialOverlap }
public sealed record AdapterTarget(string Id, string[] Candidates, string[] PotentialConflicts);
public sealed record AdapterStatus(string Id, AdapterState State, string? ModId, string? Version, string[] PotentialConflicts);

public static class Compatibility
{
    private static readonly AdapterTarget[] Targets =
    [
        new("content-patcher", ["Pathoschild.ContentPatcher"], ["ultrasmooth", "purebinarysave"]),
        new("stardew-g-core", ["K4rthus.StardewGCore"], ["ultrasmooth"]),
        new("spacecore", ["spacechase0.SpaceCore"], ["ultrasmooth", "purebinarysave"]),
        new("alternative-textures", ["PeacefulEnd.AlternativeTextures"], ["ultrasmooth"]),
        new("farm-type-manager", ["Esca.FarmTypeManager"], ["ultrasmooth"]),
        new("custom-companions", ["PeacefulEnd.CustomCompanions"], ["ultrasmooth"]),
        new("world", [], ["ultrasmooth", "purebinarysave"]),
        new("npc", [], ["ultrasmooth"]),
        new("graphics", [], ["ultrasmooth"]),
    ];

    // Conflicts are hints, not proof of overlapping patches. Exact IDs are preferred;
    // names/entry DLLs are normalized by the caller for unknown third-party variants.
    public static AdapterStatus[] Inspect(IReadOnlyDictionary<string, string> installed, IReadOnlySet<string> hints)
    {
        var mods = new Dictionary<string, string>(installed, StringComparer.OrdinalIgnoreCase);
        var presentHints = new HashSet<string>(hints, StringComparer.OrdinalIgnoreCase);
        return Targets.Select(target =>
        {
            string? id = target.Candidates.FirstOrDefault(mods.ContainsKey);
            string? version = id is null ? null : mods[id];
            string[] conflicts = target.PotentialConflicts.Where(presentHints.Contains).ToArray();
            AdapterState state = target.Candidates.Length != 0 && id is null
                ? AdapterState.Missing
                : conflicts.Length != 0 ? AdapterState.PotentialOverlap : AdapterState.DetectedUnqualified;
            return new AdapterStatus(target.Id, state, id, version, conflicts);
        }).ToArray();
    }
}


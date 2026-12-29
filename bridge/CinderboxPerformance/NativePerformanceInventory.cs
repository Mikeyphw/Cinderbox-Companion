using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

// Read-only launch snapshot. A preference is not proof a patch actually applied.
// Only the main launcher's assembly can supply native hook evidence.
internal static class NativePerformanceInventory
{
    private static readonly (string Id, string Key, string Property, string Section, string Overlap)[] Features =
    [
        ("raw-file-cache", "useRawFileCache", "UseRawFileCache", "ContentLoading", "CP JSON/asset caches; different layer"),
        ("animal-updates", "useOptimizedAnimalUpdates", "UseOptimizedAnimalUpdates", "GameLoop", "none of CP01–CP08"),
        ("delayed-actions", "useOptimizedDelayedActions", "UseOptimizedDelayedActions", "GameLoop", "none of CP01–CP08"),
        ("event-profiling", "enableEventProfiling", "EnableEventProfiling", "ModEvents", "CP09 event timings; diagnostic overhead"),
        ("performance-logging", "performanceLogging", "PerformanceLogging", "ModEvents", "CP07 timings; diagnostic overhead")
    ];

    internal static object Capture()
    {
        var launcher = AppDomain.CurrentDomain.GetAssemblies().FirstOrDefault(a => a.GetName().Name == "Cinderbox");
        var values = new Dictionary<string, bool?>(StringComparer.OrdinalIgnoreCase);
        var runtimeFlags = new HashSet<string>(StringComparer.Ordinal);
        var hooks = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal);
        foreach (var f in Features) hooks[f.Id] = new(StringComparer.Ordinal);
        string source = "unavailable", hookStatus = "launcher-not-loaded";
        int? eventProfilingThresholdMs = null;
        // AndroidPaths.InitializeConfig receives the actual runtime flags from the
        // launcher before SMAPI starts; these take precedence over preferences.
        try
        {
            var paths = typeof(IModHelper).Assembly.GetType("StardewModdingAPI.Mobile.AndroidPaths");
            const BindingFlags flags = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static;
            if (paths?.GetProperty("IsInitialized", flags)?.GetValue(null) is true)
            {
                foreach (var f in Features)
                {
                    var property = paths.GetProperty(f.Property, flags);
                    if (property?.PropertyType == typeof(bool) && property.GetValue(null) is bool value)
                        { values[f.Id] = value; runtimeFlags.Add(f.Id); }
                }
                if (paths.GetProperty("EventProfilingThreshold", flags)?.GetValue(null) is int threshold)
                    eventProfilingThresholdMs = threshold;
                if (values.Count > 0) source = "smapi-android-runtime-config";
            }
        }
        catch { /* Older or non-Android SMAPI: unknown. */ }
        if (launcher != null)
        {
            try
            {
                var types = launcher.GetTypes();
                const BindingFlags flags = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
                // Read exact settings type/static fields if this launcher exposes them.
                foreach (var type in types.Where(t => t.Name is "GamePerformanceSettings" or "PlatformGameConfig"))
                {
                    foreach (var f in Features)
                    {
                        var field = type.GetField("<" + f.Property + ">k__BackingField", flags)
                            ?? type.GetField(f.Property, flags);
                        if (!values.ContainsKey(f.Id) && field?.FieldType == typeof(bool) && field.GetValue(null) is bool value)
                        { values[f.Id] = value; source = source == "unavailable" ? "launcher-static-settings" : source + "+launcher-static-settings"; }
                    }
                }
                // Resolve an explicitly exposed launcher config path, never scan storage.
                foreach (var type in types.Where(t => t.Name is "AppPaths" or "PlatformGameConfig" or "GamePaths"))
                {
                    var prop = type.GetProperty("ConfigPath", flags);
                    if (prop?.PropertyType != typeof(string) || prop.GetMethod?.IsStatic != true) continue;
                    try
                    {
                        if (prop.GetValue(null) is string path && Path.IsPathFullyQualified(path) &&
                            Path.GetFileName(path).Equals("config.ini", StringComparison.OrdinalIgnoreCase) &&
                            File.Exists(path) && new FileInfo(path).Length <= 128 * 1024)
                        {
                            foreach (var pair in ParseIni(File.ReadLines(path).Take(4096)))
                                if (!values.ContainsKey(pair.Key)) values[pair.Key] = pair.Value;
                            source = source == "unavailable" ? "launcher-config.ini" : source + "+launcher-config.ini";
                            break;
                        }
                    }
                    catch { /* optional evidence */ }
                }
            }
            catch { /* unknown is preferable to inferring preferences */ }
            try
            {
                const int maxMethods = 16384;
                const int maxEvidence = 24;
                var methods = Harmony.GetAllPatchedMethods().Take(maxMethods + 1).ToArray();
                hookStatus = methods.Length > maxMethods ? "truncated" : "inspected";
                foreach (var method in methods.Take(maxMethods))
                {
                    var patches = Harmony.GetPatchInfo(method);
                    if (patches == null) continue;
                    foreach (var patch in patches.Prefixes.Concat(patches.Postfixes).Concat(patches.Transpilers).Concat(patches.Finalizers))
                    {
                        var type = patch.PatchMethod.DeclaringType;
                        if (type?.Assembly != launcher) continue;
                        string? feature = type.Name switch
                        {
                            "AnimalUpdateOptimizationPatch" => "animal-updates",
                            "DelayedActionOptimizationPatch" => "delayed-actions",
                            _ => null
                        };
                        if (feature != null && hooks[feature].Count < maxEvidence)
                            hooks[feature].Add(patch.owner + ":" + method.DeclaringType?.FullName + "." + method.Name);
                    }
                }
            }
            catch { hookStatus = "inspection-unavailable"; }
        }
        return new
        {
            launcher = launcher?.GetName().Version?.ToString(), launcherMvid = launcher?.ManifestModule.ModuleVersionId,
            preferenceSource = source, hookStatus, eventProfilingThresholdMs,
            features = Features.Select(f => new
            {
                id = f.Id, preference = values.TryGetValue(f.Id, out var enabled) && enabled.HasValue ? enabled.Value ? "enabled" : "disabled" : "unknown",
                observed = hooks[f.Id].Count > 0 ? "native-harmony-patch" : runtimeFlags.Contains(f.Id) ? "smapi-runtime-config" : "unknown",
                hooks = hooks[f.Id].OrderBy(x => x, StringComparer.Ordinal).ToArray(), overlap = f.Overlap
            }).ToArray()
        };
    }

    internal static Dictionary<string, bool?> ParseIni(IEnumerable<string> lines)
    {
        var values = new Dictionary<string, bool?>(StringComparer.OrdinalIgnoreCase);
        string section = "";
        foreach (string raw in lines)
        {
            if (raw.Length > 4096) continue;
            string line = raw.Trim();
            if (line.StartsWith("[") && line.EndsWith("]")) { section = line[1..^1]; continue; }
            if (line.StartsWith(";") || line.StartsWith("#")) continue;
            int eq = line.IndexOf('=');
            if (eq < 0) continue;
            foreach (var f in Features)
                if (section.Equals(f.Section, StringComparison.OrdinalIgnoreCase) && line[..eq].Trim().Equals(f.Key, StringComparison.OrdinalIgnoreCase))
                {
                    bool? parsed = bool.TryParse(line[(eq+1)..].Trim(), out bool value) ? value : null;
                    // Duplicate contradictory values are not reliable evidence.
                    values[f.Id] = values.TryGetValue(f.Id, out var old) && old != parsed ? null : parsed;
                }
        }
        return values;
    }
}

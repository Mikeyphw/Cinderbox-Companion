using System.Reflection;
using HarmonyLib;

namespace CinderboxPerformance;

// Native capabilities are an explicit source-level contract, not a version-name heuristic.
// Bind each snapshot to the single loaded assembly/module and exact public API.
internal sealed class CpNativeContract
{
    internal const string Marker = "ContentPatcher.NativePerformanceCapabilities";
    internal const string QualifiedSource = "5c0e67abb36d49ab92b758496810df116cef9402";
    private const BindingFlags PublicStatic = BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly;
    internal static readonly string[] RequiredCapabilities =
    [
        "include-descendant-index-v1", "include-header-plan-v1", "include-construction-tape-v1", "lexical-template-v1",
        "native-condition-match-v1", "qualified-time-condition-memo-v1", "immutable-context-skip-v1",
        "resolved-dependency-memo-v1", "constant-value-cache-v1", "asset-request-early-exit-v1",
        "compiled-context-dependency-v1", "context-topology-invalidation-v1", "native-split-values-v1", "scoped-token-text-v1",
        "asset-candidate-plan-v1", "asset-edit-group-memo-v1", "asset-typed-dispatch-v1", "asset-locale-probe-skip-v1",
        "data-member-metadata-v1", "data-static-field-groups-v1", "map-tile-lookup-scope-v1", "map-warp-span-v1",
        "cpu-image-region-copy-v1", "native-hook-ownership-v1"
    ];
    private static readonly string[] Flags = ["IncludeConstructionEnabled", "ContextCompilationEnabled", "AssetDispatchEnabled",
        "PatchBodyOptimizationEnabled", "CpuImageCacheEnabled", "HookOwnershipEnabled", "HookOwnershipReady"];
    internal Assembly Assembly { get; }
    private readonly Type marker;
    internal string InformationalVersion { get; }
    internal string[] Capabilities { get; }
    internal bool SourceQualified => InformationalVersion == "2.9.1+" + QualifiedSource;
    private CpNativeContract(Assembly assembly, Type marker, string info, string[] capabilities)
    { Assembly = assembly; this.marker = marker; InformationalVersion = info; Capabilities = capabilities; }

    internal static bool MarkerPresent(IEnumerable<Assembly> assemblies)
    {
        foreach (var assembly in assemblies)
        {
            try { if (assembly.GetName().Name == "ContentPatcher" && assembly.GetType(Marker, false) != null) return true; }
            catch { if (assembly.GetName().Name == "ContentPatcher") return true; }
        }
        return false;
    }
    internal static bool ValidCapabilities(string[] values) => values.Length <= 128 &&
        values.All(s => !string.IsNullOrEmpty(s) && s.Length <= 128) &&
        values.Distinct(StringComparer.Ordinal).Count() == values.Length &&
        RequiredCapabilities.All(s => values.Contains(s, StringComparer.Ordinal));

    internal static bool TryBind(IEnumerable<Assembly> assemblies, out CpNativeContract? contract, out string reason)
    {
        contract = null; reason = "native contract unavailable";
        try
        {
            var candidates = assemblies.Where(a => a.GetName().Name == "ContentPatcher").ToArray();
            if (candidates.Length != 1) { reason = "missing/ambiguous CP assembly"; return false; }
            var assembly = candidates[0]; var marker = assembly.GetType(Marker, false);
            if (marker == null) return false;
            if (assembly.IsDynamic || assembly.IsCollectible || assembly.ManifestModule.ModuleVersionId == Guid.Empty ||
                marker.Assembly != assembly || marker.Module != assembly.ManifestModule ||
                !marker.IsPublic || !marker.IsAbstract || !marker.IsSealed)
            { reason = "native marker identity refused"; return false; }
            // Source identity recorded independently of the module MVID (SMAPI can rewrite assemblies).
            var info = assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
            var version = assembly.GetName().Version;
            if (info == null || version == null || !ValidBuild(info, version))
            { reason = "native assembly informational identity refused"; return false; }
            bool Protocol(string name) => marker.GetField(name, PublicStatic) is { IsLiteral: true } f &&
                f.FieldType == typeof(int) && f.GetRawConstantValue() is 1;
            if (!Protocol("ProtocolVersion") || !Protocol("HookOwnershipProtocolVersion"))
            { reason = "unsupported native contract version"; return false; }
            foreach (string name in Flags)
                if (marker.GetProperty(name, PublicStatic) is not { PropertyType: var type, GetMethod: { IsPublic: true, IsStatic: true } } p ||
                    type != typeof(bool) || p.GetIndexParameters().Length != 0)
                { reason = "native capability flag signature mismatch: " + name; return false; }
            MethodInfo? Method(string name, Type result) =>
                marker.GetMethod(name, PublicStatic, null, Type.EmptyTypes, null) is { IsGenericMethod: false } m &&
                m.ReturnType == result && m.Module == assembly.ManifestModule ? m : null;
            var cap = Method("GetCapabilities", typeof(string[]));
            if (cap == null || Method("GetOwnedHookTargets", typeof(MethodBase[])) == null || Method("GetCacheDiagnostics", typeof(string)) == null ||
                cap.Invoke(null, null) is not string[] capabilities || !ValidCapabilities(capabilities))
            { reason = "native capability API/coverage mismatch"; return false; }
            contract = new(assembly, marker, info, (string[])capabilities.Clone());
            reason = "native protocol v1; exact runtime module bound"; return true;
        }
        catch { reason = "native contract reflection refused"; return false; }
    }
    internal static bool ValidBuild(string info, Version version)
    {
        string prefix = $"{version.Major}.{version.Minor}.{version.Build}+";
        return info.StartsWith(prefix, StringComparison.Ordinal) && info.Length == prefix.Length + 40 &&
            info[prefix.Length..].All(Uri.IsHexDigit);
    }
    private bool Flag(string name) => marker.GetProperty(name, PublicStatic)!.GetValue(null) is true;
    internal bool TryTargets(out MethodBase[] targets, out string reason)
    {
        targets = []; reason = "native contract disabled/not ready";
        try
        {
            if (!Flag("HookOwnershipEnabled") || !Flag("HookOwnershipReady")) return false;
            if (marker.GetMethod("GetOwnedHookTargets", PublicStatic)!.Invoke(null, null) is not MethodBase[] claims ||
                !CpNativeOwnership.ValidateTargets(Assembly, claims, out targets) || !ExactOwnershipShapes(targets))
            { targets = []; reason = "invalid native target snapshot"; return false; }
            reason = "native protocol v1 ready"; return true;
        }
        catch { targets = []; reason = "native contract reflection refused"; return false; }
    }
    internal static bool ExactOwnershipShapes(MethodBase[] methods)
    {
        if (methods.Length != 7) return false;
        string[][] parameters = [["String", "IContext"], ["IInvariantSet"], [], ["IContext"],
            ["IGameContentHelper", "IInvariantSet", "ContextUpdateType"], ["AssetRequestedEventArgs", "Boolean"],
            ["String", "Int32&", "Int32&", "IRawTextureData&", "Texture2D&"]];
        string[] results = ["", "Void", "IEnumerable`1", "Boolean", "Void", "Void", "Void"];
        for (int i = 0; i < methods.Length; i++)
        {
            if (!methods[i].GetParameters().Select(p => p.ParameterType.Name).SequenceEqual(parameters[i])) return false;
            if (i != 0 && (methods[i] is not MethodInfo method || method.ReturnType.Name != results[i])) return false;
        }
        return true;
    }
    internal object Report(bool inspectOwnership)
    {
        var flags = new Dictionary<string, bool>();
        string diagnostic = ""; string diagnosticsState = "unavailable";
        try
        {
            foreach (string name in Flags) flags[name] = Flag(name);
            if (marker.GetMethod("GetCacheDiagnostics", PublicStatic)!.Invoke(null, null) is string value && value.Length <= 16384)
            { diagnostic = value; diagnosticsState = "native"; }
        }
        catch { diagnosticsState = "native diagnostics refused"; }
        bool ready = TryTargets(out var targets, out var reason);
        return new { detected = true, identity = Assembly.FullName, informationalVersion = InformationalVersion,
            moduleMvid = Assembly.ManifestModule.ModuleVersionId, protocol = 1, ownershipProtocol = 1,
            sourceQualified = SourceQualified, capabilities = Capabilities, flags, diagnosticsState, diagnostic,
            counters = ParseCounters(diagnostic), ownershipReady = ready, ownershipReason = reason,
            ownership = inspectOwnership && ready ? InspectOwners(targets) : null };
    }
    // Preserve the authoritative text as well as bounded numeric counters. Each section
    // extends until the next known section; semicolons also occur inside a section.
    internal static Dictionary<string, long> ParseCounters(string text)
    {
        var result = new Dictionary<string, long>(StringComparer.Ordinal);
        if (text.Length > 16384) return result;
        string section = "";
        var sections = new HashSet<string>(["lexical","include","construction","time","constants","image","dispatch","bodies"], StringComparer.Ordinal);
        foreach (var match in System.Text.RegularExpressions.Regex.Matches(text, @"([A-Za-z][A-Za-z0-9_-]{0,63})\s*=\s*([0-9]+)?"))
        {
            var m = (System.Text.RegularExpressions.Match)match;
            string key = m.Groups[1].Value;
            if (sections.Contains(key) && !m.Groups[2].Success) { section = key; continue; }
            if (section.Length != 0 && m.Groups[2].Success && long.TryParse(m.Groups[2].Value, out long number) && result.Count < 128)
                result.TryAdd(section + "." + key, number);
        }
        return result;
    }
    internal static object[] InspectOwners(MethodBase[] targets)
    {
        return targets.Select(target =>
        {
            var info = Harmony.GetPatchInfo(target);
            var hooks = new List<object>(); bool conflict = false;
            void Add(IEnumerable<Patch> patches, string kind)
            {
                foreach (var patch in patches)
                {
                    bool observer = patch.owner == CpDetailedProfiler.Owner &&
                        CpHookOwnership.IsObserver(patch.owner,patch.PatchMethod) &&
                        (kind == "prefix" && (patch.PatchMethod.Name is "Prefix" or "EventPrefix") ||
                         kind == "finalizer" && patch.PatchMethod.Name == "Finalizer");
                    if (!observer) conflict = true;
                    if (hooks.Count < 64) hooks.Add(new { kind, owner = patch.owner, method = patch.PatchMethod.DeclaringType?.FullName + "." + patch.PatchMethod.Name,
                        moduleMvid = patch.PatchMethod.Module.ModuleVersionId, observer });
                }
            }
            if (info != null) { Add(info.Prefixes,"prefix"); Add(info.Postfixes,"postfix"); Add(info.Transpilers,"transpiler"); Add(info.Finalizers,"finalizer"); }
            return (object)new { target = target.DeclaringType?.FullName + "." + target.Name, token = target.MetadataToken,
                moduleMvid = target.Module.ModuleVersionId, conflict, hooks = hooks.ToArray() };
        }).ToArray();
    }
    internal static object Capture(bool inspectOwnership)
    {
        var assemblies = AppDomain.CurrentDomain.GetAssemblies();
        if (TryBind(assemblies, out var contract, out var reason))
            try { return contract!.Report(inspectOwnership); } catch { reason = "native report refused"; }
        return new { detected = MarkerPresent(assemblies), reason };
    }
}

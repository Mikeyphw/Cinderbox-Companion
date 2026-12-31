using System.Reflection;

namespace CinderboxPerformance;

// A version string or a mod ID is not an ownership claim. Only the ready
// native contract, from the actual declaring module, can cede a hook.
internal static class CpNativeOwnership
{
    private const string Marker = "ContentPatcher.NativePerformanceCapabilities";
    internal const string UltraType = "UltraSmooth.Optimizers.ContentPatcherOptimizer";
    private const string Framework = "ContentPatcher.Framework.";
    internal sealed record Slot(string Type, string Method, int Parameters, string? Prefix, string? Postfix);
    // Registration order is irrelevant; reconciliation uses the reverse
    // dependency order (image, manager, asset, context leaves, constructor).
    internal static readonly Slot[] Slots =
    [
        new(Framework + "ModTokenContext", ".ctor", 2, null, "ModTokenContext_Constructor_Postfix"),
        new(Framework + "ModTokenContext", "UpdateContext", 1, "ModTokenContext_UpdateContext_Prefix", null),
        new(Framework + "ModTokenContext", "GetContexts", 0, "GetContexts_Prefix", null),
        new(Framework + "Conditions.Condition", "UpdateContext", 1, "Condition_UpdateContext_Prefix", null),
        new(Framework + "PatchManager", "UpdateContext", 3, "PatchManager_UpdateContext_Prefix", null),
        new(Framework + "PatchManager", "OnAssetRequested", 2, "OnAssetRequested_Prefix", null),
        new(Framework + "Patches.EditImagePatch", "LoadSourceImage", 5, "LoadSourceImage_Prefix", "LoadSourceImage_Postfix")
    ];
    private const BindingFlags PublicStatic = BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly;

    // Even older native forks must not be wrapped by the legacy unpinned
    // SCO serializer adapter. Do not invoke capability code for this fence.
    internal static bool HasNativeFork()
    {
        try
        {
            return AppDomain.CurrentDomain.GetAssemblies().Any(a => a.GetName().Name == "ContentPatcher" &&
                a.GetType(Marker, false)?.Assembly == a);
        }
        catch { return false; }
    }

    internal static bool TryCapture(out MethodBase[] targets, out string reason)
    {
        targets = [];
        reason = "native contract unavailable";
        try
        {
            var assemblies = AppDomain.CurrentDomain.GetAssemblies().Where(a => a.GetName().Name == "ContentPatcher").ToArray();
            if (assemblies.Length != 1) { reason = "missing/ambiguous CP assembly"; return false; }
            var assembly = assemblies[0];
            var marker = assembly.GetType(Marker, false);
            if (marker == null || marker.Assembly != assembly || !marker.IsPublic || !marker.IsAbstract || !marker.IsSealed) return false;
            var version = marker.GetField("HookOwnershipProtocolVersion", PublicStatic);
            if (version?.IsLiteral != true || version.FieldType != typeof(int) || version.GetRawConstantValue() is not 1)
            { reason = "unsupported native contract version"; return false; }
            bool Flag(string name) => marker.GetProperty(name, PublicStatic)?.GetValue(null) is true;
            if (!Flag("HookOwnershipEnabled") || !Flag("HookOwnershipReady"))
            { reason = "native contract disabled/not ready"; return false; }
            var method = marker.GetMethod("GetOwnedHookTargets", PublicStatic, null, Type.EmptyTypes, null);
            if (method?.ReturnType != typeof(MethodBase[]) || method.Invoke(null, null) is not MethodBase[] claims ||
                !ValidateTargets(assembly, claims, out targets))
            { reason = "invalid native target snapshot"; return false; }
            reason = "native protocol v1 ready";
            return true;
        }
        catch { targets = []; reason = "native contract reflection refused"; return false; }
    }

    internal static bool ValidateTargets(Assembly assembly, MethodBase[] claims, out MethodBase[] targets)
    {
        targets = [];
        if (claims.Length != Slots.Length || claims.Any(m => m == null) || claims.Distinct().Count() != Slots.Length) return false;
        var ordered = new MethodBase[Slots.Length];
        for (int i = 0; i < Slots.Length; i++)
        {
            var slot = Slots[i];
            var matches = claims.Where(m => m.Module.Assembly == assembly && m.Module == assembly.ManifestModule &&
                m.DeclaringType?.FullName == slot.Type && m.Name == slot.Method && !m.IsStatic &&
                !m.ContainsGenericParameters && m.GetParameters().Length == slot.Parameters &&
                (slot.Method == ".ctor" ? m is ConstructorInfo : m is MethodInfo)).ToArray();
            if (matches.Length != 1) return false;
            ordered[i] = matches[0];
        }
        targets = ordered;
        return true;
    }

    internal static bool ExactUltra(MethodInfo? method, string? expected, Guid mvid) =>
        expected != null && method != null && method.IsStatic && method.Name == expected &&
        method.DeclaringType?.FullName == UltraType && method.Module.ModuleVersionId == mvid &&
        method.Module.Assembly.GetName().Name == "UltraSmooth";

    internal static bool MatchesShape(Slot slot, string? prefix, string? postfix, bool other) =>
        !other && prefix == slot.Prefix && postfix == slot.Postfix;

    internal static bool MatchesRegistration(MethodBase[] targets, MethodBase original, MethodInfo? prefix,
        MethodInfo? postfix, bool other, Guid ultraMvid)
    {
        int index = Array.IndexOf(targets, original);
        if (index < 0 || index >= Slots.Length) return false;
        var slot = Slots[index];
        return MatchesShape(slot, prefix?.Name, postfix?.Name, other) &&
            (prefix == null || ExactUltra(prefix, slot.Prefix, ultraMvid)) &&
            (postfix == null || ExactUltra(postfix, slot.Postfix, ultraMvid));
    }
}

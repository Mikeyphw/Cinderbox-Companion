using System.Reflection;
using HarmonyLib;

namespace CinderboxPerformance;

// Only our precisely identified observer prefixes/finalizers are transparent.
// Unknown Harmony owners (including other patches using our observer ID) are conflicts.
internal static class CpHookOwnership
{
    internal static string[] Foreign(MethodBase method, string owner)
    {
        var info = Harmony.GetPatchInfo(method);
        if (info == null) return [];
        return info.Prefixes.Concat(info.Postfixes).Concat(info.Transpilers).Concat(info.Finalizers)
            .Where(p => p.owner != owner &&
                !IsObserver(p.owner, p.PatchMethod) && !CompatibleMutation(method, owner, p.owner, p.PatchMethod))
            .Select(p => p.owner).Distinct(StringComparer.Ordinal).OrderBy(x => x, StringComparer.Ordinal).ToArray();
    }
    internal static bool IsObserver(string owner, MethodInfo method) =>
        (owner == CpDetailedProfiler.Owner && method.DeclaringType == typeof(CpDetailedProfiler) &&
        method.Name is "Prefix" or "EventPrefix" or "Finalizer") ||
        (owner == "Mikeyphw.CinderboxPerformance.SCO07SCO08" &&
        method.DeclaringType?.Assembly == typeof(CpHookOwnership).Assembly &&
        method.DeclaringType.FullName == "CinderboxPerformance.ScoStaticRuntime" &&
        method.Name is "ContextPrefix" or "ContextFinalizer") ||
        (owner == "Mikeyphw.CinderboxPerformance.SCO11HF02" &&
        method.DeclaringType?.Assembly == typeof(CpHookOwnership).Assembly &&
        method.DeclaringType.FullName == "CinderboxPerformance.ScoResolutionRuntime" &&
        method.Name is "ScopePrefix" or "ScopeFinalizer") ||
        (owner == "Mikeyphw.CinderboxPerformance.SCO11HF03" &&
        method.DeclaringType?.Assembly == typeof(CpHookOwnership).Assembly && method.DeclaringType.FullName == "CinderboxPerformance.ScoValueRuntime" && method.Name is "ScopePrefix" or "ScopeFinalizer");

    // Both adapters bracket the SAME native alias write. Neither changes its
    // arguments/result, and both independently invalidate their own versions.
    // Do not grant either ID blanket observer status on other methods.
    internal static bool CompatibleMutation(MethodBase target, string owner, string other, MethodInfo patch)
    {
        if (target.Name != "AddAliasTokenName" ||
            target.DeclaringType?.FullName != "ContentPatcher.Framework.ModTokenContext" ||
            target.Module.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1") ||
            patch.DeclaringType?.Assembly != typeof(CpHookOwnership).Assembly ||
            patch.Name is not ("MutationPrefix" or "MutationFinalizer")) return false;
        return (owner, other, patch.DeclaringType.FullName) switch
        {
            ("Mikeyphw.CinderboxPerformance.SCO06", "Mikeyphw.CinderboxPerformance.SCO11HF02", "CinderboxPerformance.ScoResolutionRuntime") => true,
            ("Mikeyphw.CinderboxPerformance.SCO11HF02", "Mikeyphw.CinderboxPerformance.SCO06", "CinderboxPerformance.ScoDependencyRuntime") => true,
            _ => false
        };
    }

    internal static bool HasForeign(MethodBase method, string owner)
    {
        try
        {
            var info = Harmony.GetPatchInfo(method);
            if (info == null) return false;
            // Fast path for the ordinary case, no sorting or array creation.
            if (info.Owners.Any(x => x != owner && x != CpDetailedProfiler.Owner &&
                x != "Mikeyphw.CinderboxPerformance.SCO07SCO08" && x != "Mikeyphw.CinderboxPerformance.SCO11HF02" && x != "Mikeyphw.CinderboxPerformance.SCO11HF03" && x != "Mikeyphw.CinderboxPerformance.SCO06")) return true;
            return info.Owners.Any(x => x != owner) &&
                info.Prefixes.Concat(info.Postfixes).Concat(info.Transpilers).Concat(info.Finalizers)
                    .Any(p => p.owner != owner && !IsObserver(p.owner, p.PatchMethod) && !CompatibleMutation(method, owner, p.owner, p.PatchMethod));
        }
        catch { return true; }
    }

    // A fresh snapshot per synchronous construction/context boundary avoids
    // querying Harmony's serialized patch info for every unpatched member.
    // Never retain this snapshot across independent boundaries.
    internal sealed class Snapshot
    {
        private readonly HashSet<MethodBase>? patched;
        private readonly Dictionary<(MethodBase, string), bool> inspected = new();
        internal Snapshot()
        {
            try { patched = Harmony.GetAllPatchedMethods().ToHashSet(); }
            catch { patched = null; }
        }
        internal bool HasForeign(MethodBase method, string owner)
        {
            if (patched == null) return CpHookOwnership.HasForeign(method, owner);
            if (!patched.Contains(method)) return false;
            var key = (method, owner);
            if (!inspected.TryGetValue(key, out bool result))
                inspected.Add(key, result = CpHookOwnership.HasForeign(method, owner));
            return result;
        }
        internal bool AnyForeign(IEnumerable<MethodBase> methods, string owner)
        { foreach (var method in methods) if (HasForeign(method, owner)) return true; return false; }
    }

    internal static string Summary(IEnumerable<MethodBase> methods, string owner)
    {
        try { return string.Join(", ", methods.SelectMany(m => Foreign(m, owner)).Distinct(StringComparer.Ordinal).Take(12)); }
        catch { return "inspection unavailable"; }
    }

    internal static object[] Describe(IEnumerable<MethodBase> methods, string owner) => methods.Select(method =>
    {
        string[] owners;
        try { owners = Foreign(method, owner); }
        catch { owners = ["inspection-unavailable"]; }
        return (object)new { target = method.DeclaringType?.FullName + "." + method.Name, foreignOwners = owners };
    }).ToArray();
}

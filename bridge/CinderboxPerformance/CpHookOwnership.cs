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
                !IsObserver(p.owner, p.PatchMethod))
            .Select(p => p.owner).Distinct(StringComparer.Ordinal).OrderBy(x => x, StringComparer.Ordinal).ToArray();
    }
    internal static bool IsObserver(string owner, MethodInfo method) =>
        owner == CpDetailedProfiler.Owner && method.DeclaringType == typeof(CpDetailedProfiler) &&
        method.Name is "Prefix" or "EventPrefix" or "Finalizer";

    internal static bool HasForeign(MethodBase method, string owner)
    {
        try
        {
            var info = Harmony.GetPatchInfo(method);
            if (info == null) return false;
            // Fast path for the ordinary case, no sorting or array creation.
            if (info.Owners.Any(x => x != owner && x != CpDetailedProfiler.Owner)) return true;
            return info.Owners.Contains(CpDetailedProfiler.Owner) &&
                info.Prefixes.Concat(info.Postfixes).Concat(info.Transpilers).Concat(info.Finalizers)
                    .Any(p => p.owner != owner && !IsObserver(p.owner, p.PatchMethod));
        }
        catch { return true; }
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

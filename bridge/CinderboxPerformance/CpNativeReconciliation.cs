using System.Reflection;

namespace CinderboxPerformance;

// All-or-nothing admission from a startup snapshot. Pure planner shared by the
// Harmony adapter and managed tests; no patch is removed until it succeeds.
internal static class CpNativeReconciliation
{
    internal sealed record Registration(MethodBase Target, MethodInfo Method, string Kind);

    internal static bool TryPlan(MethodBase[] targets, IReadOnlyList<Registration> registrations, Guid mvid,
        out Registration[] removals, out string reason)
    {
        removals = [];
        reason = "invalid native snapshot";
        if (targets.Length != CpNativeOwnership.Slots.Length || targets.Distinct().Count() != targets.Length) return false;
        var plan = new List<Registration>();
        foreach (int index in new[] { 6, 4, 5, 1, 2, 3, 0 })
        {
            var target = targets[index];
            var slot = CpNativeOwnership.Slots[index];
            var all = registrations.Where(r => r.Target == target).ToArray();
            var ultra = all.Where(r => r.Method.DeclaringType?.FullName == CpNativeOwnership.UltraType &&
                r.Method.Module.ModuleVersionId == mvid).ToArray();
            if (ultra.Length == 0) continue;
            var prefixes = ultra.Where(p => p.Kind == "prefix").ToArray();
            var postfixes = ultra.Where(p => p.Kind == "postfix").ToArray();
            if (prefixes.Length > 1 || postfixes.Length > 1 ||
                !CpNativeOwnership.MatchesRegistration(targets, target, prefixes.SingleOrDefault()?.Method,
                    postfixes.SingleOrDefault()?.Method, ultra.Length != prefixes.Length + postfixes.Length, mvid) ||
                ultra.Any(p => all.Count(x => x.Method == p.Method) != 1))
            {
                reason = "reconciliation refused: unexpected/duplicate registration at " + slot.Type + "." + slot.Method;
                return false;
            }
            plan.AddRange(ultra);
        }
        removals = plan.ToArray();
        reason = "native reconciliation preflight accepted";
        return true;
    }
}

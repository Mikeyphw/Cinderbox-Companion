using System.Reflection;
using HarmonyLib;

namespace CinderboxPerformance;

// Guard only the process-local speculative snapshot dictionaries. PBS keeps
// its disk snapshots, normal state-hash qualification, and native restore.
internal sealed class SvoSnapshotFence
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO06HF01";
    private const BindingFlags Static = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly Harmony harmony = new(Owner);
    private static SvoSnapshotFence? active;
    private readonly Dictionary<MethodBase, Lane> targets = new();
    private readonly List<Lane> lanes = [];
    private long generation;
    private sealed class Lane(string name, MethodInfo prewarm, MethodInfo restore, MethodInfo clear, Action reset)
    {
        internal readonly string Name = name;
        internal readonly MethodInfo Prewarm = prewarm, Restore = restore, Clear = clear;
        internal readonly Action Reset = reset;
        internal long Published = -1, Cleared, Failures;
    }

    internal static SvoSnapshotFence? Install(Assembly pbs)
    {
        if (active != null || pbs.ManifestModule.ModuleVersionId != SvoRuntime.PbsMvid) return null;
        var r = new SvoSnapshotFence();
        try
        {
            active = r;
            r.Add(pbs, "FinalAssetSnapshotCache", "PrewarmSnapshot", "TryRestore", "ClearPrewarmedSnapshots",
                "_prewarmedSnapshots", typeof(bool));
            r.Add(pbs, "MapSnapshotCache", "Prewarm", "TryRestoreAndInject", "ClearPrewarmed",
                "_prewarmed", typeof(int));
            if (r.lanes.Count == 0) { r.Stop(); return null; }
            return r;
        }
        catch { r.Stop(); return null; }
    }

    private void Add(Assembly pbs, string name, string prewarm, string restore, string clear, string field, Type result)
    {
        Lane? lane = null;
        try
        {
            var type = pbs.GetType("PureBinarySave.Core." + name, true)!;
            var warm = type.GetMethod(prewarm, Static, null, [typeof(string)], null);
            var read = type.GetMethods(Static).Single(m => m.Name == restore);
            var reset = type.GetMethod(clear, Static, null, Type.EmptyTypes, null);
            var storage = type.GetField(field, Static)?.FieldType;
            // The pinned Clear helper clears only a concurrent in-memory
            // dictionary. Refuse unfamiliar types or foreign behavior.
            if (warm?.ReturnType != typeof(bool) || read.ReturnType != result || reset?.ReturnType != typeof(void) ||
                storage?.IsGenericType != true || storage.GetGenericTypeDefinition() != typeof(System.Collections.Concurrent.ConcurrentDictionary<,>) ||
                read.GetParameters().Length != 2 || read.GetParameters()[1].ParameterType != typeof(string) ||
                new[] { warm, read, reset }.Any(m => !m.IsStatic || CpHookOwnership.HasForeign(m, Owner))) return;
            lane = new Lane(name, warm, read, reset, reset.CreateDelegate<Action>());
            targets.Add(warm, lane); targets.Add(read, lane);
            harmony.Patch(warm, prefix: Hook(nameof(WarmPrefix)), postfix: Hook(nameof(WarmPostfix)));
            harmony.Patch(read, prefix: Hook(nameof(RestorePrefix)));
            lanes.Add(lane);
        }
        catch
        {
            if (lane != null)
            {
                Unpatch(lane.Prewarm); Unpatch(lane.Restore);
                targets.Remove(lane.Prewarm); targets.Remove(lane.Restore);
            }
        }
    }

    private static HarmonyMethod Hook(string name) => new(typeof(SvoSnapshotFence), name);
    internal void Invalidate() => Interlocked.Increment(ref generation);
    private static bool Foreign(Lane lane) => CpHookOwnership.HasForeign(lane.Prewarm, Owner) ||
        CpHookOwnership.HasForeign(lane.Restore, Owner) || CpHookOwnership.HasForeign(lane.Clear, Owner);

    private static void WarmPrefix(out long __state)
    { __state = active is { } r ? Interlocked.Read(ref r.generation) : -1; }

    private static void WarmPostfix(MethodBase __originalMethod, long __state, bool __result)
    {
        var r = active;
        if (!__result || __state < 0 || r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Exchange(ref lane.Published, __state);
        if (__state != Interlocked.Read(ref r.generation)) r.ClearStale(lane);
    }

    private static void RestorePrefix(MethodBase __originalMethod)
    {
        var r = active;
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        long published = Interlocked.Read(ref lane.Published);
        if (published >= 0 && published != Interlocked.Read(ref r.generation)) r.ClearStale(lane);
    }

    private void ClearStale(Lane lane)
    {
        try
        {
            if (Foreign(lane)) return;
            lane.Reset();
            Interlocked.Exchange(ref lane.Published, -1);
            Interlocked.Increment(ref lane.Cleared);
        }
        catch { Interlocked.Increment(ref lane.Failures); }
    }

    internal object Report() => new { generation = Interlocked.Read(ref generation),
        lanes = lanes.Select(l => new { name = l.Name, published = Interlocked.Read(ref l.Published),
            cleared = Interlocked.Read(ref l.Cleared), failures = Interlocked.Read(ref l.Failures) }).ToArray() };

    private void Unpatch(MethodBase target)
    { try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets.Keys) Unpatch(target);
    }
}

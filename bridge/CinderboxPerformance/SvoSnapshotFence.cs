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
    private MethodInfo? mapDiskRead;
    private long mapFileMissing, mapFilePresent, mapDiskReads, mapStateMismatch, mapOtherReject, mapDiskAccepted;
    private sealed class Lane(string name, MethodInfo prewarm, MethodInfo restore, MethodInfo clear, Action reset)
    {
        internal readonly string Name = name;
        internal readonly MethodInfo Prewarm = prewarm, Restore = restore, Clear = clear;
        internal readonly Action Reset = reset;
        internal long Published = -1, Cleared, Failures, PrewarmAttempts, PrewarmHits, RestoreAttempts, RestoreHits, RestoreMisses, RestoredEntries;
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
            harmony.Patch(read, prefix: Hook(nameof(RestorePrefix)), postfix: Hook(result == typeof(int) ? nameof(MapRestored) : nameof(AssetRestored)));
            lanes.Add(lane);
            if (result == typeof(int)) AddMapDiagnostics(type, read);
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

    private void AddMapDiagnostics(Type map, MethodInfo restore)
    {
        try
        {
            var disk = map.GetMethods(Static).Single(m => m.Name == "TryReadMapsFromDisk");
            var args = disk.GetParameters();
            if (disk.ReturnType != typeof(bool) || args.Length != 6 ||
                args[0].ParameterType != typeof(string) || args[1].ParameterType != typeof(string) ||
                args[2].ParameterType != typeof(long) || args[3].ParameterType != typeof(long) ||
                args[4].ParameterType != typeof(long).MakeByRefType() || !args[4].IsOut ||
                !args[5].ParameterType.IsByRef || CpHookOwnership.HasForeign(disk, Owner)) return;
            mapDiskRead = disk;
            harmony.Patch(disk, postfix: Hook(nameof(MapDiskResult)));
            harmony.Patch(restore, transpiler: Hook(nameof(MapFileProbe)));
        }
        catch
        {
            if (mapDiskRead != null) Unpatch(mapDiskRead);
            mapDiskRead = null;
        }
    }

    // Observe the native disk existence check itself (no duplicate I/O).
    private static IEnumerable<CodeInstruction> MapFileProbe(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var list = instructions.Select(i => new CodeInstruction(i)).ToList();
        if (CpHookOwnership.HasForeign(__originalMethod, Owner)) return list;
        var native = typeof(File).GetMethod(nameof(File.Exists), [typeof(string)]);
        var matches = list.Where(i => i.opcode == System.Reflection.Emit.OpCodes.Call && Equals(i.operand, native)).ToArray();
        if (matches.Length != 1) return list;
        matches[0].operand = typeof(SvoSnapshotFence).GetMethod(nameof(MapFileExists), Static)!;
        return list;
    }
    private static bool MapFileExists(string? path)
    {
        bool exists = File.Exists(path);
        if (active is { } r)
        {
            if (exists) Interlocked.Increment(ref r.mapFilePresent);
            else Interlocked.Increment(ref r.mapFileMissing);
        }
        return exists;
    }
    private static void MapDiskResult(bool __result, long __3, ref long __4)
    {
        if (active is not { } r) return;
        Interlocked.Increment(ref r.mapDiskReads);
        if (__result) Interlocked.Increment(ref r.mapDiskAccepted);
        else if (__3 != 0 && __4 != 0 && __3 != __4) Interlocked.Increment(ref r.mapStateMismatch);
        else Interlocked.Increment(ref r.mapOtherReject);
    }
    private static HarmonyMethod Hook(string name) => new(typeof(SvoSnapshotFence), name);
    internal void Invalidate() => Interlocked.Increment(ref generation);
    private static bool Foreign(Lane lane) => CpHookOwnership.HasForeign(lane.Prewarm, Owner) ||
        CpHookOwnership.HasForeign(lane.Restore, Owner) || CpHookOwnership.HasForeign(lane.Clear, Owner);

    private static void WarmPrefix(MethodBase __originalMethod, out long __state)
    {
        var r = active;
        __state = r == null ? -1 : Interlocked.Read(ref r.generation);
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Increment(ref lane.PrewarmAttempts);
        // A stale previously published entry can otherwise be returned as a
        // native prewarm hit and incorrectly relabeled as current generation.
        long published = Interlocked.Read(ref lane.Published);
        if (published >= 0 && published != __state) r.ClearStale(lane);
    }

    private static void WarmPostfix(MethodBase __originalMethod, long __state, bool __result)
    {
        var r = active;
        if (!__result || __state < 0 || r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Increment(ref lane.PrewarmHits);
        Interlocked.Exchange(ref lane.Published, __state);
        if (__state != Interlocked.Read(ref r.generation)) r.ClearStale(lane);
    }

    private static void RestorePrefix(MethodBase __originalMethod)
    {
        var r = active;
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Increment(ref lane.RestoreAttempts);
        long published = Interlocked.Read(ref lane.Published);
        if (published >= 0 && published != Interlocked.Read(ref r.generation)) r.ClearStale(lane);
    }

    private static void MapRestored(MethodBase __originalMethod, int __result) => RecordRestore(__originalMethod, __result);
    private static void AssetRestored(MethodBase __originalMethod, bool __result) => RecordRestore(__originalMethod, __result ? 1 : 0);
    private static void RecordRestore(MethodBase original, int count)
    {
        if (active is not { } r || !r.targets.TryGetValue(original, out var lane)) return;
        if (count > 0) { Interlocked.Increment(ref lane.RestoreHits); Interlocked.Add(ref lane.RestoredEntries, count); }
        else Interlocked.Increment(ref lane.RestoreMisses);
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

    internal object Report() => new { mapDisk = new { installed = mapDiskRead != null, mapFilePresent, mapFileMissing, mapDiskReads, mapDiskAccepted, mapStateMismatch, mapOtherReject }, generation = Interlocked.Read(ref generation),
        lanes = lanes.Select(l => new { name = l.Name, published = Interlocked.Read(ref l.Published),
            cleared = Interlocked.Read(ref l.Cleared), failures = Interlocked.Read(ref l.Failures), prewarmAttempts = Interlocked.Read(ref l.PrewarmAttempts), prewarmHits = Interlocked.Read(ref l.PrewarmHits), restoreAttempts = Interlocked.Read(ref l.RestoreAttempts), restoreHits = Interlocked.Read(ref l.RestoreHits), restoreMisses = Interlocked.Read(ref l.RestoreMisses), restoredEntries = Interlocked.Read(ref l.RestoredEntries) }).ToArray() };

    private void Unpatch(MethodBase target)
    { try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets.Keys) Unpatch(target);
        if (mapDiskRead != null) Unpatch(mapDiskRead);
    }
}

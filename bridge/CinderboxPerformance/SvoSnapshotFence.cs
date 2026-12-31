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
    private Func<string, string>? mapPath;
    private Func<string>? targetFolder;
    [ThreadStatic] private static bool readingMapWarm;
    [ThreadStatic] private static (string Path, string Hash)? warmProof;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, string> mapProofs = new(StringComparer.Ordinal);
    private long equivalentDiskReuses;
    private MethodInfo? mapDiskRead, mapCapture;
    private long mapCaptureCalls, mapCaptureTicks;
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
            harmony.Patch(warm, prefix: Hook(nameof(WarmPrefix)), postfix: Hook(nameof(WarmPostfix)), finalizer: Hook(nameof(WarmFinalizer)));
            harmony.Patch(read, prefix: Hook(nameof(RestorePrefix)), postfix: Hook(result == typeof(int) ? nameof(MapRestored) : nameof(AssetRestored)));
            lanes.Add(lane);
            if (result == typeof(int)) { AddMapDiagnostics(type, read); AddMapCapture(type); }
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
            var path = map.GetMethod("GetCacheFilePath", Static, null, [typeof(string)], null);
            if (path?.ReturnType == typeof(string)) mapPath = path.CreateDelegate<Func<string, string>>();
            var target = map.Assembly.GetType("PureBinarySave.Core.FinalAssetSnapshotCache")?.GetProperty("CurrentTargetSaveFolder", Static)?.GetMethod;
            if (target?.ReturnType == typeof(string)) targetFolder = target.CreateDelegate<Func<string>>();
            mapDiskRead = disk;
            harmony.Patch(disk, prefix: Hook(nameof(MapDiskPrefix)), postfix: Hook(nameof(MapDiskResult)));
            harmony.Patch(restore, transpiler: Hook(nameof(MapFileProbe)));
        }
        catch
        {
            if (mapDiskRead != null) Unpatch(mapDiskRead);
            mapDiskRead = null;
        }
    }

    private void AddMapCapture(Type map)
    {
        try
        {
            var method = map.GetMethods(Static).Single(m => m.Name == "CaptureAndSaveFromXTileContent");
            if (method.ReturnType != typeof(void) || method.GetParameters().Length != 2 ||
                CpHookOwnership.HasForeign(method, Owner)) return;
            harmony.Patch(method, prefix: Hook(nameof(CapturePrefix)), finalizer: Hook(nameof(CaptureFinalizer)));
            mapCapture = method;
        }
        catch { }
    }
    private static void CapturePrefix(out long __state)
    { __state = System.Diagnostics.Stopwatch.GetTimestamp(); }
    private static Exception? CaptureFinalizer(Exception? __exception, long __state)
    {
        if (active is { } r)
        {
            Interlocked.Increment(ref r.mapCaptureCalls);
            Interlocked.Add(ref r.mapCaptureTicks, System.Diagnostics.Stopwatch.GetTimestamp() - __state);
        }
        return __exception;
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
    // A map prewarm is a decoded disk snapshot. Retain it across a broad
    // invalidation only when the exact disk bytes native restore would read
    // still match. PBS still checks state hash, mod signature and language.
    private static string? FileHash(string path)
    {
        try
        {
            using var file = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            if (file.Length > 64L * 1024 * 1024) return null;
            return Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(file));
        }
        catch { return null; }
    }
    private static void MapDiskPrefix(string __0, out string? __state)
    {
        __state = null;
        if (!readingMapWarm || active is not { } r) return;
        r.mapProofs.TryRemove(__0, out _);
        __state = FileHash(__0);
    }
    private static void MapDiskResult(string __0, bool __result, long __3, ref long __4, string? __state)
    {
        if (active is not { } r) return;
        Interlocked.Increment(ref r.mapDiskReads);
        if (__result)
        {
            Interlocked.Increment(ref r.mapDiskAccepted);
            if (readingMapWarm && __state != null && FileHash(__0) == __state)
                warmProof = (__0, __state);
        }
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
        readingMapWarm = lane.Name == "MapSnapshotCache"; warmProof = null;
        // A stale previously published entry can otherwise be returned as a
        // native prewarm hit and incorrectly relabeled as current generation.
        long published = Interlocked.Read(ref lane.Published);
        if (published >= 0 && published != __state) r.ClearStale(lane);
    }

    private static void WarmPostfix(MethodBase __originalMethod, long __state, bool __result)
    {
        var r = active;
        var proof = warmProof; warmProof = null; readingMapWarm = false;
        if (!__result || __state < 0 || r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Increment(ref lane.PrewarmHits);
        if (proof is { } verified && lane.Name == "MapSnapshotCache" && r.mapProofs.Count < 16)
            r.mapProofs[verified.Path] = verified.Hash;
        Interlocked.Exchange(ref lane.Published, __state);
        if (__state != Interlocked.Read(ref r.generation)) r.ClearStale(lane);
    }

    private static Exception? WarmFinalizer(Exception? __exception)
    {
        if (__exception != null) { readingMapWarm = false; warmProof = null; }
        return __exception;
    }

    private static void RestorePrefix(MethodBase __originalMethod, string? __1)
    {
        var r = active;
        if (r == null || !r.targets.TryGetValue(__originalMethod, out var lane)) return;
        Interlocked.Increment(ref lane.RestoreAttempts);
        long published = Interlocked.Read(ref lane.Published);
        if (published >= 0 && published != Interlocked.Read(ref r.generation))
        {
            if (lane.Name == "MapSnapshotCache" && !Foreign(lane) && r.mapPath != null)
            {
                try
                {
                    string? folder = __1 ?? r.targetFolder?.Invoke();
                    string? path = string.IsNullOrEmpty(folder) ? null : r.mapPath(folder);
                    if (path != null && r.mapProofs.TryRemove(path, out string? expected) && FileHash(path) == expected)
                    { Interlocked.Increment(ref r.equivalentDiskReuses); return; }
                }
                catch { }
            }
            r.ClearStale(lane);
        }
    }

    private static void MapRestored(MethodBase __originalMethod, int __result) => RecordRestore(__originalMethod, __result);
    private static void AssetRestored(MethodBase __originalMethod, bool __result) => RecordRestore(__originalMethod, __result ? 1 : 0);
    private static void RecordRestore(MethodBase original, int count)
    {
        if (active is not { } r || !r.targets.TryGetValue(original, out var lane)) return;
        if (lane.Name == "MapSnapshotCache") r.mapProofs.Clear();
        if (count > 0) { Interlocked.Increment(ref lane.RestoreHits); Interlocked.Add(ref lane.RestoredEntries, count); }
        else Interlocked.Increment(ref lane.RestoreMisses);
    }

    private void ClearStale(Lane lane)
    {
        try
        {
            if (Foreign(lane)) return;
            lane.Reset();
            if (lane.Name == "MapSnapshotCache") mapProofs.Clear();
            Interlocked.Exchange(ref lane.Published, -1);
            Interlocked.Increment(ref lane.Cleared);
        }
        catch { Interlocked.Increment(ref lane.Failures); }
    }

    internal object Report() => new { mapDisk = new { installed = mapDiskRead != null, mapFilePresent, mapFileMissing, mapDiskReads, mapDiskAccepted, mapStateMismatch, mapOtherReject, mapCaptureCalls, equivalentDiskReuses, captureMs = mapCaptureTicks * 1000d / System.Diagnostics.Stopwatch.Frequency }, generation = Interlocked.Read(ref generation),
        lanes = lanes.Select(l => new { name = l.Name, published = Interlocked.Read(ref l.Published),
            cleared = Interlocked.Read(ref l.Cleared), failures = Interlocked.Read(ref l.Failures), prewarmAttempts = Interlocked.Read(ref l.PrewarmAttempts), prewarmHits = Interlocked.Read(ref l.PrewarmHits), restoreAttempts = Interlocked.Read(ref l.RestoreAttempts), restoreHits = Interlocked.Read(ref l.RestoreHits), restoreMisses = Interlocked.Read(ref l.RestoreMisses), restoredEntries = Interlocked.Read(ref l.RestoredEntries) }).ToArray() };

    private void Unpatch(MethodBase target)
    { try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { } }
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets.Keys) Unpatch(target);
        if (mapDiskRead != null) Unpatch(mapDiskRead);
        if (mapCapture != null) Unpatch(mapCapture);
    }
}

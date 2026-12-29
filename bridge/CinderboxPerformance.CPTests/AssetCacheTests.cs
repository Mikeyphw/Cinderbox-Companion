using CinderboxPerformance;
using Newtonsoft.Json.Linq;

internal static class AssetCacheTests
{
    private static void Check(bool ok, string reason) { if (!ok) throw new Exception(reason); }
    internal static void Run(string root)
    {
        var dir = Path.Combine(root, "asset");
        var cache = new CpTokenCache(dir);
        const string identity = "runtime|pack|Data/Events|locale";
        Dictionary<string, string> NewAsset() => new(StringComparer.Ordinal) { ["old"] = "before", ["delete"] = "bye", ["other"] = "other-mod" };
        CpAssetPlan.RecordEdit[] records = [new("old", "new"), new("new", "added"), new("delete", null), new("absent", null)];
        var initial = NewAsset();
        var plan = CpAssetPlan.Create(identity, initial, records, [], '/')!;
        Check(plan != null, "eligible record plan");
        // Independent original mutation simulation, including deletion/insertion order.
        initial["old"] = "new"; initial["new"] = "added"; initial.Remove("delete"); initial.Remove("absent");
        var observed = plan!.Observe(initial);
        Check(observed != null && cache.TryWrite(plan.Key, observed), "persist observed postimage");
        var warm = NewAsset();
        warm["other"] = "changed by another mod";
        var warmPlan = CpAssetPlan.Create(identity, warm, records, [], '/')!;
        Check(warmPlan.Key == plan.Key, "unrelated asset edits must not be overwritten or invalidate relevant delta");
        Check(new CpTokenCache(dir).TryRead(warmPlan.Key, out var token), "persistent reopen");
        var replay = warmPlan.PrepareReplay(warm, token!);
        Check(replay != null, "validate persisted delta");
        CpAssetPlan.Apply(warm, replay!);
        initial["other"] = "changed by another mod";
        Check(initial.SequenceEqual(warm), "exact dictionary mutation order and other mod's entry preserved");
        var changed = NewAsset(); changed["old"] = "different";
        Check(CpAssetPlan.Create(identity, changed, records, [], '/')!.Key != plan.Key, "preimage invalidation");
        Check(CpAssetPlan.Create(identity + "2", NewAsset(), records, [], '/')!.Key != plan.Key, "runtime/pack/target identity invalidation");
        Check(CpAssetPlan.Create(identity, NewAsset(), [new("old", "different")], [], '/')!.Key != plan.Key, "patch content invalidation");
        Check(CpAssetPlan.Create(identity, NewAsset(), records.Reverse().ToArray(), [], '/')!.Key != plan.Key, "patch order invalidation");
        Check(CpAssetPlan.Create(identity, NewAsset(), [new("old", "x"), new("OLD", "y")], [], '/') == null, "case alias refusal");
        Check(CpAssetPlan.Create(identity, new(StringComparer.OrdinalIgnoreCase), records, [], '/') == null, "unknown comparer refusal");
        Check(CpAssetPlan.Create(identity, NewAsset(), records, [new("old", 0, "x")], '/') == null, "mixed edits refusal");
        var unmodified = NewAsset();
        Check(plan.Observe(unmodified) == null, "cold mismatch not admitted");
        var malformed = (JObject)token!.DeepClone();
        malformed["ops"]![0]!["key"] = "other";
        Check(plan.PrepareReplay(unmodified, malformed) == null && unmodified.SequenceEqual(NewAsset()), "malformed mutation makes no changes");
        unmodified["old"] = "changed after key computation";
        Check(plan.PrepareReplay(unmodified, token) == null, "revalidate live preimage");

        Dictionary<string, string> FieldsAsset() => new() { ["field"] = "x/y//z", ["untouched"] = "old" };
        CpAssetPlan.FieldEdit[] fields = [new("field", 1, "new"), new("field", 2, ""), new("field", 1, "last")];
        var source = FieldsAsset();
        var fieldPlan = CpAssetPlan.Create(identity, source, [], fields, '/')!;
        source["field"] = "x/last//z";
        var fieldPost = fieldPlan.Observe(source);
        Check(fieldPost != null && cache.TryWrite(fieldPlan.Key, fieldPost), "field postimage persistence");
        var fieldWarm = FieldsAsset();
        Check(cache.TryRead(fieldPlan.Key, out var fieldToken), "field warm reopen");
        var fieldReplay = fieldPlan.PrepareReplay(fieldWarm, fieldToken!);
        Check(fieldReplay != null, "field warm validation");
        CpAssetPlan.Apply(fieldWarm, fieldReplay!);
        Check(source.SequenceEqual(fieldWarm), "delimiter, duplicate index, and empty field parity");
        Check(CpAssetPlan.Create(identity, FieldsAsset(), [], [new("field", 4, "x")], '/') == null, "invalid index bypass");
        Check(CpAssetPlan.Create(identity, FieldsAsset(), [], [new("missing", 0, "x")], '/') == null, "missing preimage bypass");
        Check(CpAssetPlan.Create(identity, FieldsAsset(), [], fields, '^') == null, "different delimiter validity");
        string path = Path.Combine(dir, fieldPlan.Key + ".cpt");
        var bytes = File.ReadAllBytes(path); bytes[^1] ^= 1; File.WriteAllBytes(path, bytes);
        Check(!cache.TryRead(fieldPlan.Key, out _), "checksum failure falls back");
        Check(CpAssetPlan.Create(identity, FieldsAsset(), [], [new("field", 0, new string('x', CpTokenCache.MaxSourceChars + 1))], '/') == null, "size bound");
        Console.WriteLine("CP05 patched-asset delta persistence contracts passed.");
    }
}

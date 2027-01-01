using System.Reflection;
using CinderboxPerformance;
using Newtonsoft.Json.Linq;

internal static class ScoFlatTests
{
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    public sealed class Config
    {
        public string? Action { get; set; }
        public string? Target { get; set; }
        public string? FromFile { get; set; }
        public string? LogName { get; set; }
        public List<string> Mutable { get; } = [];
        public Config() { }
        public Config(Config other)
        {
            Action = other.Action; Target = other.Target; FromFile = other.FromFile; LogName = other.LogName;
            Mutable.AddRange(other.Mutable);
        }
    }
    public sealed class Loader
    {
        public int Splits, Names;
        public IEnumerable<Config> SplitPatches(IEnumerable<Config> rows)
        {
            Splits++;
            foreach (var p in rows)
            {
                string[] targets = (p.Target ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
                if (targets.Length <= 1) { p.Target = targets.FirstOrDefault() ?? p.Target; yield return p; }
                else foreach (string t in targets) yield return new Config(p) { Target = t, LogName = p.LogName ?? "Load " + t };
            }
        }
        public void UniquelyNamePatches(Config[] rows)
        {
            Names++;
            foreach (var p in rows) p.LogName ??= "Load " + p.Target;
            foreach (var group in rows.GroupBy(p => p.LogName, StringComparer.OrdinalIgnoreCase).Where(g => g.Count() > 1))
            { int i = 0; foreach (var p in group) p.LogName += $" #{++i}"; }
        }
    }
    private static Config[] Input(string mutable, string targets = "A, a, B") =>
    [
        new Config { Action = "Load", Target = targets, FromFile = "a.png", LogName = "same", Mutable = { mutable } },
        new Config { Action = "Load", Target = " A ", FromFile = "b.png", LogName = "same", Mutable = { mutable } }
    ];
    internal static void Run(string dir)
    {
        var cache = new ScoFlatIncludePlan(Path.Combine(dir, "flat-tape"), "fixture");
        var factory = typeof(ScoFlatIncludeRuntime).GetMethod("CreateBridge", BindingFlags.Static | BindingFlags.NonPublic)!.MakeGenericMethod(typeof(Config));
        var split = typeof(Loader).GetMethod(nameof(Loader.SplitPatches))!;
        var name = typeof(Loader).GetMethod(nameof(Loader.UniquelyNamePatches))!;
        var props = new[] { "Action", "Target", "FromFile", "LogName" }.Select(p => typeof(Config).GetProperty(p)!).ToArray();
        var bridge = factory.Invoke(null, [cache, split, name, typeof(Config).GetConstructor([typeof(Config)])!, props])!;
        var prep = bridge.GetType().GetMethod("Prepare", BindingFlags.Instance | BindingFlags.NonPublic)!;
        var done = bridge.GetType().GetMethod("Complete", BindingFlags.Instance | BindingFlags.NonPublic)!;
        var loader = new Loader();
        Config[] Prepare(Config[] input)
        {
            var rows = (Config[])prep.Invoke(bridge, [loader, input, true])!;
            done.Invoke(bridge, [loader, rows]); return rows;
        }
        var cold = Prepare(Input("first"));
        Check(cold.Length == 3 && cold.Select(p => p.LogName).SequenceEqual(new[] { "same #1", "same #2", "same #3" }), "native order and names");
        cold[0].Mutable.Add("mutation"); cold[0].LogName = "changed";
        var second = Input("second");
        var warm = Prepare(second);
        Check(loader.Splits == 1 && loader.Names == 1 && warm.Select(p => p.LogName).SequenceEqual(new[] { "same #1", "same #2", "same #3" }), "flat split and name replay");
        Check(ReferenceEquals(warm[2], second[1]) && !ReferenceEquals(warm[0], second[0]) &&
            warm.All(p => p.Mutable.SequenceEqual(new[] { "second" })), "native identity and fresh mutable payload");
        var changed = Prepare(Input("third", "X, Y"));
        Check(loader.Splits == 2 && loader.Names == 2 && changed[0].Target == "X", "changed branch recompiles");
        var shared = Input("shared"); shared[1] = shared[0];
        _ = Prepare(shared); Check(loader.Splits == 3 && loader.Names == 3, "aliased source models stay native");
        var fields = new[] { new ScoFlatIncludePlan.Input("Load", "A", null, null) };
        var plan = new ScoFlatIncludePlan.Plan(fields, [new(0, false, "A", null, null, "Load A")]);
        Check(ScoFlatIncludePlan.Decode(ScoFlatIncludePlan.Encode(plan), fields) is { } round && round.Rows.SequenceEqual(plan.Rows), "persistent exact tape");
        var bad = ScoFlatIncludePlan.Encode(plan);
        ((JArray)((JArray)bad["rows"]!)[0])[0] = 1;
        Check(ScoFlatIncludePlan.Decode(bad, fields) == null, "invalid source ordinal refused");
        Check(ScoFlatIncludePlan.Decode(ScoFlatIncludePlan.Encode(plan), [new("Load", "B", null, null)]) == null, "changed source refused");
        string rootKey = cache.Key(fields)!;
        var capacityTree = new ScoFlatIncludePlan.Tree();
        for (int i = 0; i < 1025; i++) capacityTree.Record(i.ToString(), plan);
        Check(capacityTree.Ordered.Count == 1024 && capacityTree.Truncated, "bounded wide recursive tree retains partial branches");
        var childFields = new[] { new ScoFlatIncludePlan.Input("Load", "child", null, null) };
        var childPlan = new ScoFlatIncludePlan.Plan(childFields, [new(0, false, "child", null, null, "Load child")]);
        string childKey = cache.Key(childFields)!;
        var tree = new ScoFlatIncludePlan.Tree { Root = rootKey };
        tree.Record(rootKey, plan); tree.Record(childKey, childPlan);
        cache.CompleteTree(tree);
        // A different dynamic branch joins (rather than replaces) the earlier
        // native-observed subtree. Subset observations cannot churn the disk.
        var otherFields = new[] { new ScoFlatIncludePlan.Input("Load", "other", null, null) };
        var otherPlan = new ScoFlatIncludePlan.Plan(otherFields, [new(0, false, "other", null, null, "Load other")]);
        string otherKey = cache.Key(otherFields)!;
        var otherTree = new ScoFlatIncludePlan.Tree { Root = rootKey };
        otherTree.Record(rootKey, plan); otherTree.Record(otherKey, otherPlan);
        cache.CompleteTree(otherTree);
        cache.CompleteTree(tree);
        Check(cache.Key(fields.ToArray()) == rootKey &&
            (long?)JObject.FromObject(cache.Report())["keyHits"] > 0, "exact process-local key memo");
        Check((long?)JObject.FromObject(cache.Report())["mergedTrees"] == 1 &&
            (long?)JObject.FromObject(cache.Report())["unchangedTrees"] == 1, "merged subtree and subset dedup");
        var reopened = new ScoFlatIncludePlan(Path.Combine(dir, "flat-tape"), "fixture");
        // Wait only for background publication in this managed fixture; no
        // blocking wait is introduced on the runtime load path.
        Check(SpinWait.SpinUntil(() =>
        {
            var report = JObject.FromObject(cache.Report());
            return (int?)report["pending"] == 0;
        }, 5000), "bounded background flat tape publication");
        Check((long?)JObject.FromObject(cache.Report())["diskFailures"] == 0, "flat tape serialization: " + JObject.FromObject(cache.Report()));
        var replayScope = new ScoFlatIncludePlan.Tree();
        reopened.OpenTree(replayScope, rootKey);
        Check(reopened.TryGet(childKey, childFields, out var direct, replayScope) &&
            direct!.Rows.SequenceEqual(childPlan.Rows) &&
            (long?)JObject.FromObject(reopened.Report())["treeDirectHits"] == 1, "recursive scope directly selects exact descendant tape");
        var again = new ScoFlatIncludePlan.Tree();
        reopened.OpenTree(again, rootKey);
        Check(reopened.TryGet(otherKey, otherFields, out _, again), "in-process tree reused directly without disk read");
        reopened.CompleteTree(again);
        Check(again.Replay == null, "completed scope does not retain prior tree");
        Check(reopened.TryGet(childKey, childFields, out var warmed) && warmed!.Rows.SequenceEqual(childPlan.Rows) &&
            (long?)JObject.FromObject(reopened.Report())["treeHits"] == 2, "persisted recursive bundle warms descendant: " + JObject.FromObject(reopened.Report()));
        Check(reopened.TryGet(otherKey, otherFields, out var otherWarm) && otherWarm!.Rows.SequenceEqual(otherPlan.Rows),
            "persistent bundle retains alternative branch without individual publication");
        reopened.Stop();
        cache.Stop();
        Console.WriteLine("SCO recursive flat preparation, native clone identity and persistent tape fixtures passed.");
    }
}

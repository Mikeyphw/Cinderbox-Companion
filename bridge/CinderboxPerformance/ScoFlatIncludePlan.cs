using System.Diagnostics;
using System.Text;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Flatten the native split/name preparation into an ordered instruction tape.
// The tape contains only immutable input/output text and source ordinals, never
// a CP model, context, migrator, condition, patch, or token result.
internal sealed class ScoFlatIncludePlan
{
    internal readonly record struct Input(string? Action, string? Target, string? File, string? Name);
    internal readonly record struct Row(int Source, bool Copy, string? Target, string? File, string? SplitName, string? FinalName);
    internal sealed record Plan(Input[] Inputs, Row[] Rows)
    {
        internal long Bytes { get; } = 256 + Inputs.Sum(x => 128L + TextBytes(x.Action, x.Target, x.File, x.Name)) +
            Rows.Sum(x => 128L + TextBytes(x.Target, x.File, x.SplitName, x.FinalName));
    }
    internal const int MaxInputs = 2048, MaxRows = 16384;
    private const long MaxPlanBytes = 4L * 1024 * 1024;
    private const int MaxTreePlans = 1024;
    private const long MaxTreeBytes = 4L * 1024 * 1024;
    private readonly CpTokenCache disk;
    private readonly ScoRecent<Plan> hot = new(256, 16L * 1024 * 1024, 4096);
    private readonly ScoRecent<string> absent = new(2048, 2048);
    private readonly object gate = new();
    private readonly string identity;
    private readonly System.Collections.Concurrent.ConcurrentQueue<(string Key, object Value, long Bytes)> publications = new();
    private readonly ScoRecent<string> openedTrees = new(512, 4096, 4096);
    private readonly ScoRecent<Tree> recentTrees = new(128, 8L * 1024 * 1024, 512);
    private readonly ScoRecent<KeyEntry> keyMemo = new(512, 4L * 1024 * 1024, 4096);
    private readonly ScoRecent<string> delayed = new(512, 4096, 4096);
    private sealed record KeyEntry(Input[] Inputs, string Key);
    private long keyHits, keyMisses, deferredWrites, mergedTrees, unchangedTrees;
    private long pendingBytes, treeReads, treeHits, treeStores, treePlans, treeRefused, treeDirectHits, partialTrees;
    internal sealed class Tree
    {
        internal string? Root;
        internal Tree? Replay;
        internal readonly Dictionary<string, Plan> Ordered = new(StringComparer.Ordinal);
        internal long Bytes;
        internal bool Truncated;
        internal void Record(string key, Plan plan)
        {
            if (Ordered.ContainsKey(key)) return;
            long bytes = plan.Bytes;
            if (Ordered.Count >= MaxTreePlans || Bytes + bytes > MaxTreeBytes) { Truncated = true; return; }
            Ordered.Add(key, plan); Bytes += bytes;
        }
    }
    private int pending, writer, stopped;
    private long hotHits, diskHits, misses, stores, refused, rows, replayTicks, compileTicks, diskFailures, savedSplits, savedNames, dropped;
    internal ScoFlatIncludePlan(string directory, string identity)
    { disk = new(directory, 32L * 1024 * 1024, 2048); this.identity = identity; }
    private static long TextBytes(params string?[] texts) => texts.Sum(x => 2L * (x?.Length ?? 0));
    private static void Add(StringBuilder text, string? value)
    {
        if (value == null) { text.Append("-;"); return; }
        text.Append(value.Length).Append(':').Append(value);
    }

    internal string? Key(Input[] input)
    {
        if (input.Length is < 1 or > MaxInputs) return null;
        // Process-local fingerprint is only an accelerator; exact input
        // equality is mandatory before returning a persisted SHA identity.
        var hash = new HashCode();
        foreach (var item in input) hash.Add(item);
        string memoKey = System.Globalization.CultureInfo.CurrentCulture.Name + "|" + hash.ToHashCode().ToString("x8");
        lock (gate)
        {
            if (keyMemo.TryGet(memoKey, out var known) && known!.Inputs.AsSpan().SequenceEqual(input))
            { keyHits++; return known.Key; }
            keyMisses++;
        }
        var text = new StringBuilder();
        foreach (var item in input)
        {
            Add(text, item.Action); Add(text, item.Target); Add(text, item.File); Add(text, item.Name);
            if (text.Length > MaxPlanBytes / 2) return null;
        }
        string key = CpTokenCache.Key("sco-flat-include-v1|" + identity + "|" + System.Globalization.CultureInfo.CurrentCulture.Name, text.ToString());
        lock (gate) keyMemo.Put(memoKey, new(input.ToArray(), key), 128L + text.Length * 2L + input.Length * 128L);
        return key;
    }
    internal bool TryGet(string key, Input[] input, out Plan? plan, Tree? scope = null)
    {
        plan = null;
        lock (gate)
        {
            if (scope?.Replay is { } replay && replay.Ordered.TryGetValue(key, out var direct) &&
                direct.Inputs.AsSpan().SequenceEqual(input))
            { treeDirectHits++; hotHits++; plan = direct; return true; }
            if (hot.TryGet(key, out var candidate))
            {
                if (candidate!.Inputs.AsSpan().SequenceEqual(input))
                {
                    hotHits++; plan = candidate;
                    if (delayed.TryGet(key, out _) && Publish(key, candidate, candidate.Bytes)) delayed.Remove(key);
                    return true;
                }
                hot.Remove(key); refused++;
            }
            if (absent.TryGet(key, out _)) { misses++; return false; }
        }
        try
        {
            if (disk.TryRead(key, out var body) && Decode(body, input) is { } decoded)
            {
                lock (gate) { hot.Put(key, decoded, decoded.Bytes); diskHits++; }
                plan = decoded; return true;
            }
        }
        catch { Interlocked.Increment(ref diskFailures); }
        lock (gate) { absent.Put(key, key, 1); misses++; }
        return false;
    }

    // Native parser output is the cold oracle. Reject missing/out-of-order rows,
    // unexpected clone or identity behavior, or over-budget artifacts.
    internal static bool Valid(Plan plan, Input[] input)
    {
        if (plan.Inputs.Length != input.Length || !plan.Inputs.AsSpan().SequenceEqual(input) ||
            plan.Rows.Length < input.Length || plan.Rows.Length > MaxRows || plan.Bytes > MaxPlanBytes) return false;
        int cursor = 0;
        for (int i = 0; i < input.Length; i++)
        {
            if (cursor >= plan.Rows.Length || plan.Rows[cursor].Source != i) return false;
            bool clone = plan.Rows[cursor].Copy;
            int n = 0;
            do
            {
                Row r = plan.Rows[cursor++];
                if (r.Copy != clone || r.FinalName == null) return false;
                n++;
            } while (cursor < plan.Rows.Length && plan.Rows[cursor].Source == i);
            if ((!clone && n != 1) || (clone && n < 2)) return false;
        }
        return cursor == plan.Rows.Length;
    }
    internal void Admit(string key, Plan plan, long elapsed)
    {
        Interlocked.Add(ref compileTicks, elapsed);
        if (!Valid(plan, plan.Inputs)) { Interlocked.Increment(ref refused); return; }
        lock (gate)
        {
            if (hot.TryGet(key, out _)) return;
            hot.Put(key, plan, plan.Bytes); absent.Remove(key); stores++;
        }
        // Cheap leaf plans stay in RAM on first sight. Persistence is
        // earned by a second observation, or by inclusion in a subtree.
        if (plan.Rows.Length < 8)
        { lock (gate) { delayed.Put(key, key, 1); deferredWrites++; } }
        else Publish(key, plan, plan.Bytes);
    }

    private string TreeKey(string root) => CpTokenCache.Key("sco-flat-include-tree-v1|" + identity, root);
    internal void OpenTree(Tree tree, string root)
    {
        if (tree.Root != null) return;
        tree.Root = root;
        lock (gate)
        {
            if (recentTrees.TryGet(root, out var remembered))
            { tree.Replay = remembered; treeHits++; return; }
            if (openedTrees.TryGet(root, out _)) return;
            openedTrees.Put(root, root, 1);
        }
        Interlocked.Increment(ref treeReads);
        try
        {
            if (!disk.TryRead(TreeKey(root), out var body) || body is not JObject o ||
                (int?)o["schema"] != 1 || (string?)o["root"] != root ||
                o["plans"] is not JArray plans || plans.Count is < 1 or > MaxTreePlans) return;
            var loaded = new Tree { Root = root };
            foreach (var item in plans)
            {
                if (item is not JObject entry || entry["key"]?.Type != JTokenType.String ||
                    entry["plan"] is not JObject value || value["inputs"] is not JArray inputs ||
                    inputs.Count is < 1 or > MaxInputs) { treeRefused++; return; }
                string key = (string)entry["key"]!;
                var fields = new Input[inputs.Count];
                for (int i = 0; i < fields.Length; i++)
                {
                    if (inputs[i] is not JArray a || a.Count != 4 ||
                        a.Any(t => t.Type is not (JTokenType.Null or JTokenType.String))) { treeRefused++; return; }
                    fields[i] = new((string?)a[0], (string?)a[1], (string?)a[2], (string?)a[3]);
                }
                if (Key(fields) != key || Decode(value, fields) is not { } plan) { treeRefused++; return; }
                loaded.Record(key, plan);
                if (loaded.Truncated) { treeRefused++; return; }
            }
            if (!loaded.Ordered.ContainsKey(root)) { treeRefused++; return; }
            lock (gate)
            {
                recentTrees.Put(root, loaded, loaded.Bytes);
                tree.Replay = loaded;
                openedTrees.Remove(root);
                foreach (var item in loaded.Ordered)
                {
                    hot.Put(item.Key, item.Value, item.Value.Bytes);
                    absent.Remove(item.Key);
                }
            }
            Interlocked.Increment(ref treeHits); Interlocked.Add(ref treePlans, loaded.Ordered.Count);
        }
        catch { Interlocked.Increment(ref treeRefused); }
    }
    internal void CompleteTree(Tree tree)
    {
        tree.Replay = null; // never retain the previous tree through a chain of new observations
        if (tree.Truncated) Interlocked.Increment(ref partialTrees);
        if (tree.Root == null || tree.Ordered.Count < 2 || !tree.Ordered.ContainsKey(tree.Root)) return;
        // The bundle is a flat, ordered tape of native-observed branches.
        // It is only a prefetch hint: each actual branch rechecks its live
        // input shape before replay, so changed branches cannot reuse stale data.
        lock (gate)
        {
            var root = tree.Root;
            if (recentTrees.TryGet(root, out var prior))
            {
                if (tree.Ordered.Keys.All(prior!.Ordered.ContainsKey))
                { unchangedTrees++; return; }
                var combined = new Tree { Root = root };
                foreach (var item in prior.Ordered) combined.Record(item.Key, item.Value);
                foreach (var item in tree.Ordered) combined.Record(item.Key, item.Value);
                if (combined.Ordered.Count == prior.Ordered.Count)
                { unchangedTrees++; return; }
                tree = combined; mergedTrees++;
            }
            if (Publish(TreeKey(root), tree, tree.Bytes))
            {
                recentTrees.Put(root, tree, tree.Bytes);
                treeStores++;
            }
        }
    }
    private bool Publish(string key, object value, long bytes)
    {
        if (Volatile.Read(ref stopped) != 0) return false;
        if (Interlocked.Increment(ref pending) > 32)
        { Interlocked.Decrement(ref pending); Interlocked.Increment(ref dropped); return false; }
        if (Interlocked.Add(ref pendingBytes, bytes) > 16L * 1024 * 1024)
        { Interlocked.Add(ref pendingBytes, -bytes); Interlocked.Decrement(ref pending); Interlocked.Increment(ref dropped); return false; }
        publications.Enqueue((key, value, bytes));
        Kick();
        return true;
    }
    private void Kick()
    {
        if (Interlocked.CompareExchange(ref writer, 1, 0) != 0) return;
        _ = Task.Run(() =>
        {
            try
            {
                while (publications.TryDequeue(out var item))
                {
                    try
                    {
                        var value = item.Value is Plan plan ? Encode(plan) : EncodeTree((Tree)item.Value);
                        if (!disk.TryWrite(item.Key, value)) PublicationFailed(item);
                    }
                    catch { PublicationFailed(item); }
                    finally { Interlocked.Decrement(ref pending); Interlocked.Add(ref pendingBytes, -item.Bytes); }
                }
            }
            finally
            {
                Volatile.Write(ref writer, 0);
                if (!publications.IsEmpty) Kick();
            }
        });
    }
    private void PublicationFailed((string Key, object Value, long Bytes) item)
    {
        Interlocked.Increment(ref diskFailures);
        lock (gate)
        {
            if (item.Value is Tree tree && tree.Root != null)
            {
                if (recentTrees.TryGet(tree.Root, out var latest) && ReferenceEquals(latest, tree)) recentTrees.Remove(tree.Root);
            }
            else if (item.Value is Plan) delayed.Put(item.Key, item.Key, 1);
        }
    }
    internal void Replayed(int count, int names, long ticks)
    {
        Interlocked.Add(ref rows, count); Interlocked.Increment(ref savedSplits);
        Interlocked.Add(ref savedNames, names); Interlocked.Add(ref replayTicks, ticks);
    }
    private static JObject EncodeTree(Tree tree) => new()
    {
        ["schema"] = new JValue(1L), ["root"] = tree.Root,
        ["plans"] = new JArray(tree.Ordered.Select(x => new JObject { ["key"] = x.Key, ["plan"] = Encode(x.Value) }))
    };
    internal static JObject Encode(Plan plan) => new()
    {
        ["schema"] = new JValue(1L),
        ["inputs"] = new JArray(plan.Inputs.Select(x => new JArray(x.Action, x.Target, x.File, x.Name))),
        ["rows"] = new JArray(plan.Rows.Select(x => new JArray(new JValue((long)x.Source), x.Copy, x.Target, x.File, x.SplitName, x.FinalName)))
    };
    internal static Plan? Decode(JToken? body, Input[] input)
    {
        if (body is not JObject o || (int?)o["schema"] != 1 ||
            o["inputs"] is not JArray inputs || inputs.Count != input.Length ||
            o["rows"] is not JArray rows || rows.Count < input.Length || rows.Count > MaxRows) return null;
        static bool Text(JToken? t) => t?.Type is JTokenType.String or JTokenType.Null;
        try
        {
            var exact = new Input[inputs.Count]; var flat = new Row[rows.Count];
            for (int i = 0; i < exact.Length; i++)
            {
                if (inputs[i] is not JArray a || a.Count != 4 || !a.All(Text)) return null;
                exact[i] = new((string?)a[0], (string?)a[1], (string?)a[2], (string?)a[3]);
            }
            for (int i = 0; i < flat.Length; i++)
            {
                if (rows[i] is not JArray a || a.Count != 6 || a[0].Type != JTokenType.Integer ||
                    a[1].Type != JTokenType.Boolean || !a.Skip(2).All(Text)) return null;
                flat[i] = new((int)a[0], (bool)a[1], (string?)a[2], (string?)a[3], (string?)a[4], (string?)a[5]);
            }
            var plan = new Plan(exact, flat);
            return Valid(plan, input) ? plan : null;
        }
        catch { return null; }
    }
    internal object Report()
    {
        lock (gate) return new { hotHits, diskHits, misses, stores, refused, rows, savedSplits, savedNames,
            replayMs = replayTicks * 1000d / Stopwatch.Frequency, compileMs = compileTicks * 1000d / Stopwatch.Frequency,
            keyHits, keyMisses, deferredWrites, mergedTrees, unchangedTrees, keyMemo = keyMemo.Report(), recentTrees = recentTrees.Report(), pending, pendingBytes, dropped, diskFailures, treeReads, treeHits, treeStores, treePlans, treeRefused, treeDirectHits, partialTrees, hot = hot.Report(), disk = disk.Report() };
    }
    internal void Stop() => Volatile.Write(ref stopped, 1);
}

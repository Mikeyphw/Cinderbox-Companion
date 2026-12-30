using CinderboxPerformance;
using HarmonyLib;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Text.Json;

internal static class Cp11Tests
{
    public interface INode { }
    public sealed class Literal(string text) : INode { public string Text { get; set; } = text; }
    public sealed class Input(INode[] parts) : INode { public INode[] Parts { get; set; } = parts; }
    public sealed class Token(string name, Input? inputArgs, bool impliedBraces) : INode
    {
        public string Name { get; set; } = name;
        public Input? InputArgs { get; set; } = inputArgs;
        public bool ImpliedBraces { get; } = impliedBraces;
    }
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    private static CpIncludeStructure New(int limit = 3, long bytes = 64 * 1024) =>
        new(typeof(INode), typeof(Literal), typeof(Token), typeof(Input), limit, bytes, 1, 2048);
    private static CpIncludeStructure? active;
    // The exact interface-return Harmony contract used by the pinned lexer hook.
    [MethodImpl(MethodImplOptions.NoInlining)]
    private static IEnumerable<INode> ParseFixture(string? raw, bool implied, bool trim)
    {
        if (raw == "broken{{") throw new InvalidOperationException("original parser error");
        return new LinkedList<INode>([new Token("Nested", new Input([new Literal("x"), new Token("inner", null, false)]), implied)]);
    }
    private static bool Prefix(string? __0, bool __1, bool __2, ref object __result, out bool __state)
    {
        __state = false;
        if (active!.TryReplay(__0, __1, __2, out var result)) { __result = result!; return false; }
        __state = true; return true;
    }
    private static void Postfix(string? __0, bool __1, bool __2, object __result, bool __state)
    { if (__state && __0 != null) active!.Capture(__0, __1, __2, __result); }

    internal static void Run()
    {
        var cache = New();
        Check(cache.CheckOriginal("  literal  ", false, true, new LinkedList<INode>([new Literal("literal")])), "simple trim parity");
        Check(cache.TryReplay("  literal  ", false, true, out var fast) &&
            ((Literal)((LinkedList<INode>)fast!).First!.Value).Text == "literal", "simple literal");
        Check(cache.TryReplay("  Season ", true, false, out var implied) &&
            ((Token)((LinkedList<INode>)implied!).First!.Value).Name == "Season", "implied name");
        Check(!cache.TryReplay("{{broken", false, false, out _), "malformed not shortcut");
        const string raw = "{{Nested: x, {{inner}}}}";
        var child = new Token("inner", null, false);
        var parent = new Token("Nested", new Input([new Literal("x"), child]), false);
        var original = new LinkedList<INode>([parent, new Token("empty", new Input([]), false)]);
        Check(cache.CheckOriginal(raw, false, false, original), "fresh structural parity");
        Check(!cache.TryReplay(raw, false, false, out _), "cold miss");
        cache.Capture(raw, false, false, original);
        Check(!cache.TryReplay(raw, false, false, out _), "first successful observation does not cache");
        cache.Capture(raw, false, false, original);
        parent.Name = "migration changed";
        child.Name = "mutated child";
        ((Literal)parent.InputArgs!.Parts[0]).Text = "mutation";
        Check(cache.TryReplay(raw, false, false, out var warm), "warm structural replay");
        var graph = (LinkedList<INode>)warm!;
        var replay = (Token)graph.First!.Value;
        Check(replay.Name == "Nested" && ((Literal)replay.InputArgs!.Parts[0]).Text == "x" &&
            ((Token)replay.InputArgs.Parts[1]).Name == "inner", "capture independent of mutations");
        Check(((Token)graph.Last!.Value).InputArgs?.Parts.Length == 0 &&
            ((Token)replay.InputArgs.Parts[1]).InputArgs == null, "null and empty input distinct");
        replay.InputArgs.Parts[0] = new Literal("changed");
        graph.Clear();
        Check(cache.TryReplay(raw, false, false, out var again) &&
            ((Literal)((Token)((LinkedList<INode>)again!).First!.Value).InputArgs!.Parts[0]).Text == "x", "replays isolated");
        Check(cache.TryReplay(raw, false, false, out var direct, directArray: true), "direct lexical array replay");
        var directNodes = (INode[])direct!;
        ((Token)directNodes[0]).Name = "changed direct";
        Check(cache.TryReplay(raw, false, false, out var directAgain, directArray: true) &&
            ((Token)((INode[])directAgain!)[0]).Name == "Nested", "fresh direct array and nodes");
        var economic = New();
        economic.Capture(raw, false, false, original, 1);
        economic.Capture(raw, false, false, original, 1);
        for (int i = 0; i < 4; i++) Check(economic.TryReplay(raw, false, false, out _, directArray: true), "bounded direct replay sample");
        Check(!economic.TryReplay(raw, false, false, out _, directArray: true), "slow direct replay declines future admission");
        economic.Capture(raw, false, false, original, 1);
        Check(!economic.TryReplay(raw, false, false, out _), "economic negative persists");
        Check(!cache.TryReplay(raw, true, false, out _) && !cache.TryReplay(raw, false, true, out _), "flags included in key");
        Check(!cache.TryReplay(new string('a', 4097), false, false, out _), "oversized source falls back");
        cache.Capture("{{bad}}", false, false, new INode[] { new Literal("fake") });
        Check(!cache.TryReplay("{{bad}}", false, false, out _), "unqualified result container refused");
        for (int i = 0; i < 100; i++)
            cache.Capture("{{scan" + i + "}}", false, false, new LinkedList<INode>([new Literal("scan")]));
        Check(cache.TryReplay(raw, false, false, out _), "one-shot scans preserve hot set");
        foreach (string key in new[] { "{{1}}", "{{2}}", "{{3}}" })
        {
            var nodes = new LinkedList<INode>([new Token(key, null, false)]);
            cache.Capture(key, false, false, nodes);
            cache.Capture(key, false, false, nodes);
        }
        using (var metrics = JsonDocument.Parse(JsonSerializer.Serialize(cache.Report())))
        {
            Check(metrics.RootElement.GetProperty("stores").GetInt64() == 4 && metrics.RootElement.GetProperty("growths").GetInt64() > 0, "frequency and adaptive growth");
            Check(metrics.RootElement.GetProperty("compiledDelegates").GetBoolean(), "compiled delegates active");
        }
        Check(!cache.TryReplay(raw, false, false, out _), "LRU eviction");
        var limited = New(100, 500);
        for (int i = 0; i < 3; i++) limited.Capture("{{oversized}}", false, false, new LinkedList<INode>([new Literal(new string('a', 1000))]));
        Check(!limited.TryReplay("{{oversized}}", false, false, out _), "byte budget refuses admission");
        cache.Stop();
        Check(!cache.TryReplay("literal", false, false, out _) && !cache.TryReplay("{{3}}", false, false, out _), "stop disables both paths");

        active = New();
        var method = typeof(Cp11Tests).GetMethod(nameof(ParseFixture), BindingFlags.NonPublic | BindingFlags.Static)!;
        var harmony = new Harmony("cbperf.cp11.fixture");
        try
        {
            harmony.Patch(method, prefix: new HarmonyMethod(typeof(Cp11Tests), nameof(Prefix)),
                postfix: new HarmonyMethod(typeof(Cp11Tests), nameof(Postfix)));
            Check(((Literal)ParseFixture("plain", false, false).Single()).Text == "plain", "Harmony interface result replacement");
            var first = (Token)ParseFixture(raw, false, false).Single();
            first.Name = "changed";
            Check(((Token)ParseFixture(raw, false, false).Single()).Name == "Nested", "Harmony repeat admits");
            Check(((Token)ParseFixture(raw, false, false).Single()).Name == "Nested", "Harmony hit path");
            try { _ = ParseFixture("broken{{", false, false); throw new Exception("expected exception"); }
            catch (InvalidOperationException ex) { Check(ex.Message == "original parser error", "original error preserved"); }
            Check(!active.TryReplay("broken{{", false, false, out _), "failed parse not admitted");
            using var report = JsonDocument.Parse(JsonSerializer.Serialize(active.Report()));
            Check(report.RootElement.GetProperty("hits").GetInt64() == 1, "hook counters");
        }
        finally { harmony.Unpatch(method, HarmonyPatchType.All, harmony.Id); active.Stop(); active = null; }
        var config = new PerformanceConfig { ContentPatcherMode = "Off", ContentPatcherIncludeOptimization = true };
        Check(config.Scenario() == "cp10", "unchanged CP10");
        var other = config.Copy(); other.ContentPatcherIncludeStructure = true;
        Check(other.Scenario() == "cp11" && !other.SameRestartOptions(config), "CP11 isolated restart option");
        other.ContentPatcherIncludeOptimization = false;
        Check(other.Scenario() == "custom", "CP11 requires CP10");
        Console.WriteLine("CP11 lexical structure isolation, exact flags, budgets and Harmony interface hooks passed.");
    }
}

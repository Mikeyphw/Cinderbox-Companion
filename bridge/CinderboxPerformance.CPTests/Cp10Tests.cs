using CinderboxPerformance;
using System.Text.Json;

internal static class Cp10Tests
{
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    private sealed class Content
    {
        public string? Format { get; set; }
        public string[] Extra { get; set; } = [];
        public string[] Changes { get; set; } = ["always allowed"];
    }
    private static IEnumerable<string> Broken()
    { yield return "first"; throw new InvalidOperationException("original malformed lex"); }
    internal static void Run()
    {
        var ops = new CpIncludeOps(2, 32 * 1024);
        foreach (var input in new[] { "", " ", "a", ",a,, b,", "a, a, A", "\t A,\u00a0 B ", "{{malformed", "{x}, {{y" })
        {
            if (!CpIncludeOps.IsLiteral(input)) continue;
            var expected = input.Split(',').Select(x => x.Trim()).Where(x => x.Length > 0);
            Check(ops.Literal(input).SequenceEqual(expected), "literal parity: " + input);
        }
        Check(!CpIncludeOps.IsLiteral("{{Random:a,b}},c"), "nested comma always delegates to original lexical parser");
        Check(CpIncludeOps.IsLiteral("{{invalid"), "no-comma shortcut preserves CP behavior");
        string key = "{{Random:a,b}},c";
        string[] original = ["{{Random: a, b}}", "c"];
        Check(!ops.TryGet(key, out _), "cold miss");
        var captured = ops.Capture(key, original);
        Check(!ops.TryGet(key, out _), "no eager parse");
        using (var e = captured.GetEnumerator()) Check(e.MoveNext(), "partial enumerate");
        Check(!ops.TryGet(key, out _), "partial result not admitted");
        Check(captured.SequenceEqual(original), "authoritative output preserved");
        Check(ops.TryGet(key, out var replay) && replay!.SequenceEqual(original), "warm replay");
        Check(replay is not string[], "private storage never escapes");
        try { _ = ops.Capture("broken", Broken()).ToArray(); throw new Exception("expected original error"); }
        catch (InvalidOperationException ex) { Check(ex.Message == "original malformed lex", "original parse exception preserved"); }
        Check(!ops.TryGet("broken", out _), "failed parse never cached");
        foreach (var name in new[] { "two", "three" }) Check(ops.Capture(name, [name]).Single() == name, "cache pressure");
        Check(!ops.TryGet(key, out _), "LRU eviction");
        Check(ops.TryGet("three", out _), "latest retained");
        var oversized = new string('x', 4097);
        Check(ops.Capture(oversized, ["value"]).Single() == "value" && !ops.TryGet(oversized, out _), "oversize falls through");
        var content = new Content();
        var props = typeof(Content).GetProperties().Where(p => p.Name != "Changes").ToArray();
        var validation = ops.InvalidFields(content, props);
        Check(!validation.Any(), "empty invalid fields");
        content.Format = "2.9.1"; content.Extra = ["x"];
        Check(validation.SequenceEqual(props.Select(p => p.Name)), "validation rereads live values in reflection order");
        content.Extra = [];
        Check(validation.SequenceEqual(new[] { "Format" }), "does not retain prior validation");
        Func<object, object?>[] getters = props.Select(p => (Func<object, object?>)(o => p.GetValue(o))).ToArray();
        var compiled = ops.InvalidFieldsCompiled(content, props, getters);
        Check(compiled.SequenceEqual(validation), "compiled validation parity");
        content.Extra = ["new"];
        Check(compiled.SequenceEqual(validation), "compiled validation reads live fields");
        using var snapshot = JsonDocument.Parse(JsonSerializer.Serialize(ops.Report()));
        Check(snapshot.RootElement.GetProperty("entries").GetInt32() <= 2 &&
            snapshot.RootElement.GetProperty("evictions").GetInt64() > 0, "bounded cache status");
        ops.Stop();
        Check(!ops.TryGet("three", out _), "stop purges cache");
        Check(ops.Capture("late", ["late"]).Single() == "late" && !ops.TryGet("late", out _), "stopped cache cannot repopulate");
        var cfg = new PerformanceConfig { ContentPatcherMode = "Off" };
        Check(cfg.Scenario() == "baseline" && !cfg.ContentPatcherIncludeOptimization, "default off");
        cfg.ContentPatcherIncludeOptimization = true;
        Check(cfg.Scenario() == "cp10", "isolated scenario");
        cfg.ContentPatcherExpressions = true;
        Check(cfg.Scenario() == "custom", "combined run not mislabelled");
        Console.WriteLine("CP10 include lexical parity, bounded live validation and qualification contracts passed.");
    }
}

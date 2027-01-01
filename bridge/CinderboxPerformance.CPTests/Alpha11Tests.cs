using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.CompilerServices;
using HarmonyLib;
using System.Xml;
using CinderboxPerformance;

internal static class Alpha11Tests
{
    private sealed record Lex(string Name, Lex[]? Children = null);
    private sealed record Part(Lex Token, Part[]? Nested, string Path);
    private sealed class ConstructorFixture
    {
        private readonly Part[] Parts;
        [MethodImpl(MethodImplOptions.NoInlining)]
        public ConstructorFixture(IEnumerable<Lex> lex, string context, string path)
        {
            this.Parts = (from token in lex
                          let input = token.Children == null ? null : Build(token.Children, context, path + "/" + token.Name)
                          select new Part(token, input, path)).ToArray();
        }
    }
    private static bool useCompiled;
    private static int executed;
    private static Part[]? BuildOrNull(IEnumerable<Lex> source, string context, string path)
    {
        if (!useCompiled) return null;
        executed++;
        return Build(source, context, path);
    }
    private static IEnumerable<CodeInstruction> PartTranspiler(IEnumerable<CodeInstruction> instructions, ILGenerator generator)
    {
        var list = instructions.Select(i => new CodeInstruction(i)).ToList();
        var field = typeof(ConstructorFixture).GetField("Parts", BindingFlags.Instance | BindingFlags.NonPublic)!;
        var helper = typeof(Alpha11Tests).GetMethod(nameof(BuildOrNull), BindingFlags.Static | BindingFlags.NonPublic)!;
        if (!CpEvaluationTransforms.PatchPartConstruction(list, generator, field, helper))
            throw new InvalidOperationException("actual constructor detour refused");
        return list;
    }
    private static Part[] Build(IEnumerable<Lex> source, string context, string path) =>
        ScoPartPlan.Build(source, context, path, (token, ctx, current) =>
            new Part(token, token.Children == null ? null : Build(token.Children, ctx, current + "/" + token.Name), current));
    private static string[] LiteralFixture() => ["root", "child", "urn:fixture"];
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run()
    {
        var roots = new Lex[] { new("a", [new("b", [new("c")])]), new("d") };
        var first = Build(roots, "context", "root");
        var second = Build(roots, "context", "root");
        Check(first.Select(x => x.Token.Name).SequenceEqual(["a", "d"]) &&
            first[0].Nested![0].Nested![0].Path == "root/a/b" && !ReferenceEquals(first[0], second[0]) &&
            !ReferenceEquals(first[0].Nested, second[0].Nested), "recursive fresh native part graph");
        var seg = new[] { "root", "child" };
        var appended = ScoPartPlan.AppendPath(seg, "leaf");
        Check(appended.SequenceEqual(["root", "child", "leaf"]) && seg.Length == 2, "fresh path append");
        int passes = 0;
        IEnumerable<Lex> Lazy() { passes++; foreach (var item in roots) yield return item; }
        Check(Build(Lazy(), "context", "root").Length == 2 && passes == 1, "native single enumeration");
        var fixture = typeof(ConstructorFixture).GetConstructors().Single();
        var il = FixtureInstructions.Read(fixture);
        var target = typeof(ConstructorFixture).GetField("Parts", BindingFlags.Instance | BindingFlags.NonPublic)!;
        var gen = new DynamicMethod("fixture", typeof(void), Type.EmptyTypes).GetILGenerator();
        Check(CpEvaluationTransforms.PatchPartConstruction(il, gen, target,
            typeof(Alpha11Tests).GetMethod(nameof(Build), BindingFlags.Static | BindingFlags.NonPublic)!), "actual compiler two-Select construction shape");
        Check(!CpEvaluationTransforms.PatchPartConstruction([], gen, target,
            typeof(Alpha11Tests).GetMethod(nameof(Build), BindingFlags.Static | BindingFlags.NonPublic)!), "unknown IL refused");

        // Execute both paths of the actual constructor detour, including the
        // branch to the original native selector pipeline.
        var harmony = new Harmony("cbperf.alpha11.constructor.fixture");
        try
        {
            harmony.Patch(fixture, transpiler: new HarmonyMethod(typeof(Alpha11Tests), nameof(PartTranspiler)));
            useCompiled = false;
            var native = (Part[])target.GetValue(new ConstructorFixture(roots, "context", "root"))!;
            Check(executed == 0, "unqualified constructor stays native");
            useCompiled = true;
            var compiled = (Part[])target.GetValue(new ConstructorFixture(roots, "context", "root"))!;
            Check(executed == 1 && compiled.Length == native.Length &&
                compiled.Select(p => p.Path).SequenceEqual(native.Select(p => p.Path)) &&
                compiled[0].Nested![0].Nested![0].Path == native[0].Nested![0].Nested![0].Path &&
                !ReferenceEquals(compiled[0], native[0]), "actual compiled constructor branch parity");
        }
        finally { useCompiled = false; harmony.Unpatch(fixture, HarmonyPatchType.All, harmony.Id); }

        var memo = new ScoResolutionMemo(2);
        var context = new object(); var other = new object(); var value = new object();
        memo.Put(context, "A", value, 1);
        Check(memo.TryGet(context, "A", 1, out var hit) && ReferenceEquals(value, hit), "positive identity hit");
        Check(!memo.TryGet(other, "A", 1, out _) && !memo.TryGet(context, "a", 1, out _), "scope and exact spelling");
        Check(!memo.TryGet(context, "A", 2, out _), "mutation generation invalidates");
        memo.Put(context, "A", value, 2); memo.Put(context, "B", value, 2); memo.Put(context, "C", value, 2);
        Check(!memo.TryGet(context, "C", 2, out _), "memo cap");

        var literals = SvoXmlLiterals.Read(typeof(Alpha11Tests).GetMethod(nameof(LiteralFixture), BindingFlags.Static | BindingFlags.NonPublic)!);
        Check(literals.SequenceEqual(["root", "child", "urn:fixture"]), "literal decoding at IL boundaries");
        var pool = new SvoXmlNamePool(8);
        pool.Observe(literals, 1);
        pool.BuildStep(1, 1);
        Check(pool.Take(1).Get("child") == null, "unfinished pool uses native fresh table");
        pool.BuildStep(1, 8);
        var table = pool.Take(1);
        Check(table.Get("child") != null && pool.Take(1).Get("child") == null, "single-use atom table");
        pool.BuildStep(1, 8);
        Check(pool.Take(2).Get("child") == null, "registration generation invalidates prepared table");
        pool.BuildStep(2, 8);
        var seeded = pool.Take(2);
        const string input = "<root xmlns='urn:fixture'><child attr='x'>Hello &amp; world</child></root>";
        static string[] ReadXml(string xml, XmlNameTable? table)
        {
            var settings = new XmlReaderSettings { NameTable = table };
            using var reader = XmlReader.Create(new StringReader(xml), settings);
            var tokens = new List<string>();
            while (reader.Read()) tokens.Add($"{reader.NodeType}:{reader.Name}:{reader.NamespaceURI}:{reader.Value}:{reader.GetAttribute("attr")}");
            return tokens.ToArray();
        }
        Check(ReadXml(input, null).SequenceEqual(ReadXml(input, seeded)), "native XML node/data parity");
        var unknown = seeded.Add(new[] {'n','e','w'}, 0, 3);
        Check(ReferenceEquals(unknown, seeded.Get("new")), "native char[] atom identity");
        Console.WriteLine("Alpha.11 recursive construction, resolution identity and XML name-table parity passed.");
    }
}

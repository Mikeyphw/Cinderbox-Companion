using System.Reflection;
using System.Reflection.Emit;
using CinderboxPerformance;
using HarmonyLib;

internal static class EvaluationTests
{
    private static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }

    internal static void Run()
    {
        // Live condition state, case sensitivity, short circuit, changing providers.
        var c = new ConditionFixture();
        c.CurrentValues = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "spring" };
        int read = 0;
        IEnumerable<string> Values()
        {
            read++;
            yield return "missing";
            read++;
            c.CurrentValues = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "summer" };
            yield return "SUMMER";
            throw new Exception("must short circuit");
        }
        Check(CpEvaluationOps.AnyCondition<ConditionFixture, IReadOnlySet<string>>(Values(), c) && read == 2, "live condition set and short circuit");
        Check(!CpEvaluationOps.AnyCondition<ConditionFixture, IReadOnlySet<string>>(["winter"], c), "condition false");
        Check(!CpEvaluationOps.AnyCondition<ConditionFixture, IReadOnlySet<string>>([], c), "empty condition values");

        string[] strings = ["", "a", null!, "é", "a"];
        Check(CpEvaluationOps.JoinValues(strings) == string.Join(", ", strings.ToArray()), "array join parity");
        int passes = 0;
        IEnumerable<string> Lazy()
        { passes++; foreach (string s in strings) yield return s; }
        Check(CpEvaluationOps.JoinValues(Lazy()) == string.Join(", ", strings) && passes == 1, "lazy provider enumerated exactly once");
        Check(CpEvaluationOps.JoinValues([]) == "", "empty join");

        object[] snapshot = Enumerable.Range(0, 64).Select(_ => new object()).ToArray();
        foreach (object candidate in snapshot.Append(new object()))
            Check(CpEvaluationOps.PendingContains(snapshot, candidate) == snapshot.Contains(candidate), "pending lookup parity");
        object[] second = [new object(), .. snapshot.Skip(1)];
        Check(!CpEvaluationOps.PendingContains(second, snapshot[0]), "new snapshot cannot reuse old index");
        Check(CpEvaluationOps.PendingContains(snapshot, snapshot[0]), "nested snapshot independence");
        Check(!CpEvaluationOps.PendingContains(Array.Empty<object>(), snapshot[0]), "empty snapshot");

        int predicates = 0;
        object[] patches = [new object(), "first", 2, "second", "skip"];
        var filtered = CpEvaluationOps.FilterLoaders<object, string>(patches, patch => { predicates++; return !Equals(patch, "skip"); });
        Check(predicates == 0, "filter remains lazy");
        Check(filtered.SequenceEqual(new[] { "first", "second" }) && predicates == patches.Length, "filter order and predicate runs on nonloaders");

        // Inspect the compiler-emitted instruction stream of source-shaped fixtures.
        // This qualifies IL matching without relying on desktop detours or game DLLs.
        var condition = typeof(ConditionFixture).GetMethod(nameof(ConditionFixture.UpdateContext))!;
        var list = FixtureInstructions.Read(condition);
        Check(CpEvaluationTransforms.Condition(list, typeof(ConditionFixture)), "condition compiler shape");
        Check(list.Any(i => i.operand is MethodInfo m && m.Name == nameof(CpEvaluationOps.AnyCondition)), "condition call rewritten");
        Check(!CpEvaluationTransforms.Condition(list, typeof(ConditionFixture)), "condition rewrite idempotent refusal");

        var join = typeof(EvaluationTests).GetMethod(nameof(JoinFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        var joinList = FixtureInstructions.Read(join);
        var generator = new DynamicMethod("local_probe", typeof(void), Type.EmptyTypes).GetILGenerator();
        Check(CpEvaluationTransforms.TokenJoin(joinList, generator, join), "token join compiler shape");
        Check(!CpEvaluationTransforms.TokenJoin(joinList, generator, join), "token join idempotent refusal");

        var manager = typeof(ManagerFixture).GetMethod(nameof(ManagerFixture.UpdateContext))!;
        var pending = FixtureInstructions.Read(manager);
        if (!CpEvaluationTransforms.Pending(pending, typeof(object), manager))
        {
            Console.WriteLine("Pending fixture locals: " + string.Join(", ", manager.GetMethodBody()!.LocalVariables.Select(v => v.LocalIndex + ":" + v.LocalType)));
            for (int i = 0; i < pending.Count; i++)
                Console.WriteLine(i + " " + pending[i].opcode.Name + " " + pending[i].operand + " labels=" + pending[i].labels.Count);
            throw new Exception("pending snapshot compiler shape");
        }
        Check(!CpEvaluationTransforms.Pending(pending, typeof(object), manager), "pending idempotent refusal");

        var loaders = typeof(EvaluationTests).GetMethod(nameof(LoaderFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        var loaderList = FixtureInstructions.Read(loaders);
        Check(CpEvaluationTransforms.Loaders(loaderList, typeof(object), typeof(string)), "fused loader compiler shape");
        Check(!CpEvaluationTransforms.Loaders(loaderList, typeof(object), typeof(string)), "fused loader idempotent refusal");
        var foreign = new List<CodeInstruction> { new(OpCodes.Nop) };
        Check(!CpEvaluationTransforms.Condition(foreign, typeof(ConditionFixture)) && foreign[0].opcode == OpCodes.Nop, "mismatch leaves original untouched");
        Console.WriteLine("CP03–CP04 expression and patch evaluation contracts passed.");
    }

    private static bool JoinFixture(IEnumerable<string> source, out string text)
    {
        string[] values = source.ToArray();
        text = string.Join(", ", values);
        return true;
    }

    private static IEnumerable<string> LoaderFixture(IEnumerable<object> source, Func<object, bool> predicate)
        => source.Where(predicate).OfType<string>();

    private sealed class ConditionFixture
    {
        public IReadOnlySet<string> CurrentValues { get; set; } = new HashSet<string>();
        public bool UpdateContext(IEnumerable<string> values) => values.Any(value => CurrentValues.Contains(value));
    }

    private sealed class ManagerFixture
    {
        private readonly HashSet<object> PendingPatches = [];
        public int UpdateContext(IEnumerable<object> queue)
        {
            object[] wasPending = Enumerable.ToArray(PendingPatches);
            PendingPatches.Clear();
            int count = 0;
            foreach (object patch in queue)
                if (Enumerable.Contains(wasPending, patch)) count++;
            return count;
        }
    }
}

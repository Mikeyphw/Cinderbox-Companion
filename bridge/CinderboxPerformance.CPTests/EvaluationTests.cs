using System.Reflection;
using System.Reflection.Emit;
using CinderboxPerformance;
using HarmonyLib;

internal static class EvaluationTests
{
    private static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }

    [Flags] private enum TestRate { OnDayStart = 1, OnLocationChange = 2, OnTimeChange = 4 }
    private static bool TestAction(string raw, out TestRate action) => Enum.TryParse(raw, true, out action);
    private static bool ActionReplay<T>(string raw, bool ignore, out T value) where T : struct, Enum => ScoEnumPlan.Action(raw, ignore, out value, true);
    private static string EnumNameFixture(TestRate rate) => rate.ToString();
    internal static void Run()
    {
        var actionIl = FixtureInstructions.Read(typeof(EvaluationTests).GetMethod(nameof(TestAction), BindingFlags.Static | BindingFlags.NonPublic)!);
        Check(CpEvaluationTransforms.PatchActionEnum(actionIl, typeof(TestRate), typeof(EvaluationTests).GetMethod(nameof(ActionReplay), BindingFlags.Static | BindingFlags.NonPublic)!), "exact action enum IL");
        foreach (string raw in new[] { "OnDayStart", "ondaystart", "OnDayStart, OnTimeChange", "3", "invalid", "" })
        {
            bool expected = Enum.TryParse<TestRate>(raw, true, out var native);
            for (int i = 0; i < 2; i++) Check(ScoEnumPlan.Action(raw, true, out TestRate cached, true) == expected && cached == native, "action enum parity");
        }
        var nameIl = FixtureInstructions.Read(typeof(EvaluationTests).GetMethod(nameof(EnumNameFixture), BindingFlags.Static | BindingFlags.NonPublic)!);
        Check(CpEvaluationTransforms.PatchEnumName(nameIl, typeof(TestRate), typeof(ScoEnumPlan).GetMethod(nameof(ScoEnumPlan.Name), BindingFlags.Static | BindingFlags.NonPublic)!), "exact enum name IL");
        foreach (TestRate value in new[] { TestRate.OnDayStart, (TestRate)3, (TestRate)0, (TestRate)255 })
        {
            var copy = value;
            Check(ScoEnumPlan.Name(ref copy) == value.ToString(), "enum name parity");
        }
        TestRate rate = 0; string? error = "unchanged";
        Check(ScoEnumPlan.Rate("OnLocationChange, OnTimeChange", ref rate, ref error, true) && rate == (TestRate)7 && error == null, "compiled update flags");
        Check(ScoEnumPlan.Rate("OnLocationChange, OnTimeChange", ref rate, ref error, true) && rate == (TestRate)7, "warm update flags");
        error = "unchanged";
        Check(!ScoEnumPlan.Rate("invalid", ref rate, ref error, true) && rate == (TestRate)7 && error == "unchanged", "invalid rate leaves native outputs untouched");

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

        int[] parent = [7, 4], child = [25];
        int[] appended = CpEvaluationOps.AppendPatchIndex(parent, child);
        Check(appended.SequenceEqual(parent.Concat(child)) && !ReferenceEquals(appended, parent), "fresh index path");
        appended[0] = 99;
        Check(parent[0] == 7 && CpEvaluationOps.AppendPatchIndex(parent, new[] { 1, 2 }).SequenceEqual(new[] { 7, 4, 1, 2 }), "index isolation and fallback");
        // The exact target syntax now used by CP: collection expression as
        // IEnumerable<int>, not an explicit array.
        IEnumerable<int> singleton = [25];
        Check(CpEvaluationOps.AppendPatchIndex(parent, singleton).SequenceEqual(parent.Concat(singleton)), "Roslyn singleton path parity");
        using (var report = System.Text.Json.JsonDocument.Parse(System.Text.Json.JsonSerializer.Serialize(CpEvaluationOps.Report())))
            Check(report.RootElement.GetProperty("patchIndexCopies").GetInt64() >= 2, "actual singleton fast-path activation");
        var indexMethod = typeof(EvaluationTests).GetMethod(nameof(IndexFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        var indexIl = FixtureInstructions.Read(indexMethod);
        Check(CpEvaluationTransforms.PatchIndex(indexIl) && !CpEvaluationTransforms.PatchIndex(indexIl), "qualified index allocation IL");
        var splitMethod = typeof(EvaluationTests).GetMethod(nameof(PathSplitFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        var splitIl = FixtureInstructions.Read(splitMethod);
        Check(CpEvaluationTransforms.PatchPathSplits(splitIl, typeof(SplitLexerFixture).GetMethod(nameof(SplitLexerFixture.SplitLexically))!,
            typeof(EvaluationTests).GetMethod(nameof(NormalizeFixture), BindingFlags.Static | BindingFlags.NonPublic)!), "two native path split IL sequences");
        var lexFixture = typeof(EvaluationTests).GetMethod(nameof(LexicalFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        Check(CpEvaluationTransforms.PatchLexicalArray(FixtureInstructions.Read(lexFixture),
            typeof(SplitLexerFixture).GetMethod(nameof(SplitLexerFixture.ParseBits))!, typeof(string),
            typeof(EvaluationTests).GetMethod(nameof(LexReplacement), BindingFlags.Static | BindingFlags.NonPublic)!), "exact lexical array IL");
        var orderFixture = typeof(EvaluationTests).GetMethod(nameof(OrderFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        Check(CpEvaluationTransforms.PatchConditionOrder(FixtureInstructions.Read(orderFixture),
            typeof(EvaluationTests).GetMethod(nameof(OrderReplacement), BindingFlags.Static | BindingFlags.NonPublic)!), "condition rank IL");
        var flatLoad = typeof(EvaluationTests).GetMethod(nameof(FlatLoadFixture), BindingFlags.Static | BindingFlags.NonPublic)!;
        var flatSplit = typeof(ScoFlatTests.Loader).GetMethod(nameof(ScoFlatTests.Loader.SplitPatches))!;
        var flatName = typeof(ScoFlatTests.Loader).GetMethod(nameof(ScoFlatTests.Loader.UniquelyNamePatches))!;
        var flatIl = FixtureInstructions.Read(flatLoad);
        Check(CpEvaluationTransforms.PatchFlatPreparation(flatIl, flatSplit, flatName, typeof(ScoFlatTests.Config),
            typeof(EvaluationTests).GetMethod(nameof(FlatPrepareFixture), BindingFlags.Static | BindingFlags.NonPublic)!,
            typeof(EvaluationTests).GetMethod(nameof(FlatCompleteFixture), BindingFlags.Static | BindingFlags.NonPublic)!), "paired native flat preparation IL");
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
        // Execute the transformed compiler IL on desktop CLR (no Harmony detours).
        // For these straight-line fixtures the original local slots are recreated
        // before a transform declares any additional locals.
        var condRun = (Func<ConditionFixture, IEnumerable<string>, bool>)EmitFixture(condition,
            typeof(Func<ConditionFixture, IEnumerable<string>, bool>),
            (il, gen) => CpEvaluationTransforms.Condition(il, typeof(ConditionFixture)));
        Check(condRun(c, ["SUMMER"]) && !condRun(c, ["winter"]), "executed rewritten condition");
        var joinRun = (JoinDelegate)EmitFixture(join, typeof(JoinDelegate),
            (il, gen) => CpEvaluationTransforms.TokenJoin(il, gen, join));
        Check(joinRun(strings, out string joined) && joined == string.Join(", ", strings), "executed rewritten join");
        var loaderRun = (Func<IEnumerable<object>, Func<object, bool>, IEnumerable<string>>)EmitFixture(loaders,
            typeof(Func<IEnumerable<object>, Func<object, bool>, IEnumerable<string>>),
            (il, gen) => CpEvaluationTransforms.Loaders(il, typeof(object), typeof(string)));
        Check(loaderRun(patches, x => !Equals(x, "skip")).SequenceEqual(new[] { "first", "second" }), "executed rewritten loader filter");
        // Pending fixture has a foreach exception region. Execute the exact
        // substituted method operand with the same two stack inputs.
        MethodInfo pendingCall = pending.Select(i => i.operand).OfType<MethodInfo>()
            .Single(m => m.Name == nameof(CpEvaluationOps.PendingContains));
        var pendingMethod = new DynamicMethod("pending_call", typeof(bool), [typeof(IEnumerable<object>), typeof(object)], typeof(EvaluationTests).Module, true);
        var pendingGen = pendingMethod.GetILGenerator();
        pendingGen.Emit(OpCodes.Ldarg_0); pendingGen.Emit(OpCodes.Ldarg_1);
        pendingGen.Emit(OpCodes.Call, pendingCall); pendingGen.Emit(OpCodes.Ret);
        var pendingRun = (Func<IEnumerable<object>, object, bool>)pendingMethod.CreateDelegate(typeof(Func<IEnumerable<object>, object, bool>));
        Check(pendingRun(snapshot, snapshot[0]) && !pendingRun(snapshot, new object()), "executed substituted pending call");
        Console.WriteLine("CP03–CP04 expression and patch evaluation contracts passed.");
    }

    private static int[] IndexFixture(int[] path, int index) => path.Concat([index]).ToArray();

    private sealed class SplitLexerFixture
    {
        public IEnumerable<string> ParseBits(string? raw, bool implied = false, bool trim = false) => [raw ?? ""];
        public IEnumerable<string> SplitLexically(string? value, string delimiter = ",", bool ignore = true, bool trim = true) =>
            (value ?? "").Split(delimiter, StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);
    }
    private static (string[], string[]) PathSplitFixture(SplitLexerFixture lexer, string target, string fromFile)
    {
        string[] targets = lexer.SplitLexically(target).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        string[] files = lexer.SplitLexically(fromFile).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        return (targets, files);
    }
    private static ScoFlatTests.Config[] FlatLoadFixture(ScoFlatTests.Loader loader, ScoFlatTests.Config[] input)
    {
        var array = loader.SplitPatches(input).ToArray();
        if (!array.Any()) return [];
        loader.UniquelyNamePatches(array);
        return array;
    }
    private static T[] FlatPrepareFixture<T>(object loader, IEnumerable<T> input) where T : class =>
        ((ScoFlatTests.Loader)loader).SplitPatches((IEnumerable<ScoFlatTests.Config>)(object)input).Cast<T>().ToArray();
    private static void FlatCompleteFixture<T>(object loader, T[] rows) where T : class =>
        ((ScoFlatTests.Loader)loader).UniquelyNamePatches((ScoFlatTests.Config[])(object)rows);

    private static string[] LexicalFixture(SplitLexerFixture lexer, string raw) => lexer.ParseBits(raw).ToArray();
    private static T[] LexReplacement<T>(object lexer, string raw, bool implied, bool trim) =>
        ((IEnumerable<T>)(object)((SplitLexerFixture)lexer).ParseBits(raw, implied, trim)).ToArray();
    private static IOrderedEnumerable<KeyValuePair<string, string?>> OrderFixture(
        IEnumerable<KeyValuePair<string, string?>> input, Func<KeyValuePair<string, string?>, int> selector) => input.OrderBy(selector);
    private static IOrderedEnumerable<KeyValuePair<string, string?>> OrderReplacement(
        IEnumerable<KeyValuePair<string, string?>> input, Func<KeyValuePair<string, string?>, int> selector) => ScoConstructionPlans.Order(input, selector, true);

    private static string[] NormalizeFixture(object lexer, string raw, string delimiter, bool ignore, bool trim) =>
        ((SplitLexerFixture)lexer).SplitLexically(raw, delimiter, ignore, trim).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();

    private delegate bool JoinDelegate(IEnumerable<string> source, out string text);

    private static Delegate EmitFixture(MethodInfo original, Type delegateType, Func<List<CodeInstruction>, ILGenerator, bool> transform)
    {
        Type[] args = original.GetParameters().Select(p => p.ParameterType).ToArray();
        if (!original.IsStatic) args = [original.DeclaringType!, .. args];
        var method = new DynamicMethod("fixture_" + original.Name, original.ReturnType, args, typeof(EvaluationTests).Module, true);
        ILGenerator gen = method.GetILGenerator();
        var locals = original.GetMethodBody()!.LocalVariables.Select(v => gen.DeclareLocal(v.LocalType, v.IsPinned)).ToArray();
        var instructions = FixtureInstructions.Read(original);
        Check(transform(instructions, gen), "runtime fixture rewrite");
        foreach (var ins in instructions)
        {
            Check(ins.labels.Count == 0 && ins.blocks.Count == 0, "straight-line fixture expected");
            if (ins.operand == null) gen.Emit(ins.opcode);
            else if (ins.operand is MethodInfo mi) gen.Emit(ins.opcode, mi);
            else if (ins.operand is ConstructorInfo ci) gen.Emit(ins.opcode, ci);
            else if (ins.operand is FieldInfo fi) gen.Emit(ins.opcode, fi);
            else if (ins.operand is string str) gen.Emit(ins.opcode, str);
            else if (ins.operand is LocalBuilder local) gen.Emit(ins.opcode, local);
            else if (ins.opcode == OpCodes.Ldloc || ins.opcode == OpCodes.Ldloc_S || ins.opcode == OpCodes.Stloc || ins.opcode == OpCodes.Stloc_S)
                gen.Emit(ins.opcode, locals[Convert.ToInt32(ins.operand)]);
            else if (ins.operand is byte b) gen.Emit(ins.opcode, b);
            else if (ins.operand is sbyte sb) gen.Emit(ins.opcode, sb);
            else if (ins.operand is int number) gen.Emit(ins.opcode, number);
            else throw new InvalidOperationException("unsupported fixture opcode " + ins.opcode);
        }
        return method.CreateDelegate(delegateType);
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

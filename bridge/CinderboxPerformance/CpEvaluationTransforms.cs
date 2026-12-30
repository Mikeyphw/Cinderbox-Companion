using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;

namespace CinderboxPerformance;

// Each edit requires one uniquely matched, unbranched instruction pattern. A
// mismatch returns the untouched method; no partial rewrite or broad LINQ hook.
internal static class CpEvaluationTransforms
{
    private static MethodInfo Op(string name) => typeof(CpEvaluationOps).GetMethod(name, BindingFlags.Static | BindingFlags.NonPublic)!;
    private static bool IsCall(CodeInstruction code, Type owner, string name, int args) =>
        (code.opcode == OpCodes.Call || code.opcode == OpCodes.Callvirt) &&
        code.operand is MethodInfo m && m.DeclaringType == owner && m.Name == name && m.GetParameters().Length == args;
    private static bool IsGenericCall(CodeInstruction code, string name, int args, Type argument) =>
        IsCall(code, typeof(Enumerable), name, args) && code.operand is MethodInfo m &&
        m.IsGenericMethod && m.GetGenericArguments().SequenceEqual(new[] { argument });
    private static bool Clean(List<CodeInstruction> list, int start, int length) =>
        list.Skip(start).Take(length).All(c => c.labels.Count == 0 && c.blocks.Count == 0);
    private static void Nop(CodeInstruction code) { code.opcode = OpCodes.Nop; code.operand = null; }
    private static void Call(CodeInstruction code, MethodInfo method) { code.opcode = OpCodes.Call; code.operand = method; }

    internal static bool PatchIndex(List<CodeInstruction> list)
    {
        var matches = Enumerable.Range(0, Math.Max(0, list.Count - 1)).Where(i =>
            IsGenericCall(list[i], "Concat", 2, typeof(int)) &&
            IsGenericCall(list[i + 1], "ToArray", 1, typeof(int)) && Clean(list, i, 2)).ToArray();
        if (matches.Length != 1) return false;
        int at = matches[0];
        Call(list[at], Op(nameof(CpEvaluationOps.AppendPatchIndex)));
        Nop(list[at + 1]);
        return true;
    }

    internal static bool PatchPathSplits(List<CodeInstruction> list, MethodInfo split, MethodInfo replacement)
    {
        var comparer = typeof(StringComparer).GetProperty(nameof(StringComparer.OrdinalIgnoreCase))!.GetMethod;
        var matches = Enumerable.Range(0, Math.Max(0, list.Count - 3)).Where(i =>
            (list[i].opcode == OpCodes.Call || list[i].opcode == OpCodes.Callvirt) && Equals(list[i].operand, split) &&
            list[i + 1].opcode == OpCodes.Call && Equals(list[i + 1].operand, comparer) &&
            IsGenericCall(list[i + 2], "Distinct", 2, typeof(string)) &&
            IsGenericCall(list[i + 3], "ToArray", 1, typeof(string)) && Clean(list, i, 4)).ToArray();
        // Target and FromFile must both match; leave the native iterator intact
        // if the compiler emits an unfamiliar sequence.
        if (matches.Length != 2) return false;
        foreach (int at in matches)
        { Call(list[at], replacement); Nop(list[at + 1]); Nop(list[at + 2]); Nop(list[at + 3]); }
        return true;
    }

    internal static bool PatchActionEnum(List<CodeInstruction> list, Type action, MethodInfo helper)
    {
        var matches = Enumerable.Range(0, list.Count).Where(i =>
            IsCall(list[i], typeof(Enum), "TryParse", 3) && list[i].operand is MethodInfo method &&
            method.IsGenericMethod && method.GetGenericArguments().SequenceEqual(new[] { action }) &&
            method.GetParameters().Select(p => p.ParameterType).SequenceEqual(new[] { typeof(string), typeof(bool), action.MakeByRefType() }) &&
            Clean(list, i, 1)).ToArray();
        if (matches.Length != 1) return false;
        Call(list[matches[0]], helper.MakeGenericMethod(action)); return true;
    }

    // Bypass precisely the native two-Select/ToArray part assignment,
    // preserving the original path for a non-qualified scope. The source
    // and fresh part array have the exact native closed generic types.
    internal static bool PatchPartConstruction(List<CodeInstruction> list, ILGenerator gen, FieldInfo field, MethodInfo helper)
    {
        if (list.Count < 3) return false;
        var stores = Enumerable.Range(1, list.Count - 1).Where(i => list[i].opcode == OpCodes.Stfld &&
            Equals(list[i].operand, field) && IsGenericCall(list[i-1], "ToArray", 1, field.FieldType.GetElementType()!)).ToArray();
        if (stores.Length != 1) return false;
        int end = stores[0];
        var selects = Enumerable.Range(0, end).Where(i => IsCall(list[i], typeof(Enumerable), "Select", 2) &&
            list[i].operand is MethodInfo m && m.IsGenericMethod).ToArray();
        if (selects.Length != 2 || selects[1] != end - 2 || end + 1 >= list.Count) return false;
        int start = -1;
        for (int i = selects[0] - 1; i >= 0; i--)
            if (list[i].opcode == OpCodes.Ldarg_0 && i + 1 < selects[0] && list[i+1].opcode == OpCodes.Ldarg_1)
            { start = i; break; }
        if (start < 0 || list.Skip(start).Take(end-start+1).Any(i => i.blocks.Count != 0)) return false;
        // The compiler-generated selector cache may branch inside the span.
        // Keep the entire native path, and don't redirect its original labels.
        var fallback = gen.DefineLabel(); var finish = gen.DefineLabel();
        var result = gen.DeclareLocal(field.FieldType);
        list[end+1].labels.Add(finish);
        var pop = new CodeInstruction(OpCodes.Pop); pop.labels.Add(fallback);
        list.InsertRange(start, new CodeInstruction[] {
            new(OpCodes.Ldarg_1), new(OpCodes.Ldarg_2), new(OpCodes.Ldarg_3),
            new(OpCodes.Call, helper), new(OpCodes.Dup), new(OpCodes.Brfalse, fallback),
            new(OpCodes.Stloc, result), new(OpCodes.Ldarg_0), new(OpCodes.Ldloc, result),
            new(OpCodes.Stfld, field), new(OpCodes.Br, finish), pop
        });
        return true;
    }

    internal static bool PatchEnumName(List<CodeInstruction> list, Type enumType, MethodInfo helper)
    {
        var matches = Enumerable.Range(0, Math.Max(0, list.Count - 1)).Where(i =>
            list[i].opcode == OpCodes.Constrained && Equals(list[i].operand, enumType) &&
            list[i + 1].opcode == OpCodes.Callvirt &&
            list[i + 1].operand is MethodInfo method && method.Name == nameof(object.ToString) &&
            method.DeclaringType == typeof(object) && method.ReturnType == typeof(string) &&
            method.GetParameters().Length == 0 && Clean(list, i, 2)).ToArray();
        if (matches.Length != 1) return false;
        int at = matches[0];
        Nop(list[at]);
        Call(list[at + 1], helper.MakeGenericMethod(enumType));
        return true;
    }

    internal static bool PatchRateEnum(List<CodeInstruction> list, ILGenerator generator, Type rate, MethodInfo helper)
    {
        if (list.Count == 0 || list[0].blocks.Count != 0) return false;
        var native = generator.DefineLabel();
        list[0].labels.Add(native);
        list.InsertRange(0, new CodeInstruction[] {
            new(OpCodes.Ldarg_1), new(OpCodes.Ldarg_2), new(OpCodes.Ldarg_3),
            new(OpCodes.Call, helper.MakeGenericMethod(rate)), new(OpCodes.Brfalse, native),
            new(OpCodes.Ldc_I4_1), new(OpCodes.Ret)
        });
        return true;
    }

    internal static bool PatchLiteralPlan(List<CodeInstruction> list, ILGenerator generator, MethodInfo helper, Type managed)
    {
        if (list.Count == 0 || list[0].blocks.Count != 0) return false;
        // Instance + raw + path + exact out args. The helper never changes
        // them on refusal. Native method entry remains the branch target.
        var native = generator.DefineLabel();
        list[0].labels.Add(native);
        list.InsertRange(0, new CodeInstruction[] {
            new(OpCodes.Ldarg_0), new(OpCodes.Ldarg_1), new(OpCodes.Ldarg_3),
            new(OpCodes.Ldarg_S, (byte)4), new(OpCodes.Ldarg_S, (byte)5),
            new(OpCodes.Call, helper.MakeGenericMethod(managed)), new(OpCodes.Brfalse, native),
            new(OpCodes.Ldc_I4_1), new(OpCodes.Ret)
        });
        return true;
    }

    internal static bool PatchFlatPreparation(List<CodeInstruction> list, MethodInfo split, MethodInfo name,
        Type patch, MethodInfo prepare, MethodInfo complete)
    {
        var splits = Enumerable.Range(0, Math.Max(0, list.Count - 1)).Where(i =>
            (list[i].opcode == OpCodes.Call || list[i].opcode == OpCodes.Callvirt) && Equals(list[i].operand, split) &&
            IsGenericCall(list[i + 1], "ToArray", 1, patch) && Clean(list, i, 2)).ToArray();
        var names = Enumerable.Range(0, list.Count).Where(i =>
            (list[i].opcode == OpCodes.Call || list[i].opcode == OpCodes.Callvirt) && Equals(list[i].operand, name) &&
            Clean(list, i, 1)).ToArray();
        if (splits.Length != 1 || names.Length != 1 || names[0] <= splits[0] + 1) return false;
        Call(list[splits[0]], prepare.MakeGenericMethod(patch)); Nop(list[splits[0] + 1]);
        Call(list[names[0]], complete.MakeGenericMethod(patch)); return true;
    }

    internal static bool PatchLexicalArray(List<CodeInstruction> list, MethodInfo parse, Type lex, MethodInfo replacement)
    {
        var matches = Enumerable.Range(0, Math.Max(0, list.Count - 1)).Where(i =>
            (list[i].opcode == OpCodes.Call || list[i].opcode == OpCodes.Callvirt) && Equals(list[i].operand, parse) &&
            IsGenericCall(list[i + 1], "ToArray", 1, lex) && Clean(list, i, 2)).ToArray();
        if (matches.Length != 1) return false;
        Call(list[matches[0]], replacement.MakeGenericMethod(lex)); Nop(list[matches[0] + 1]);
        return true;
    }

    internal static bool PatchConditionOrder(List<CodeInstruction> list, MethodInfo replacement)
    {
        var matches = Enumerable.Range(0, list.Count).Where(i =>
            IsCall(list[i], typeof(Enumerable), "OrderBy", 2) && list[i].operand is MethodInfo m &&
            m.IsGenericMethod && m.GetGenericArguments().SequenceEqual(
                new[] { typeof(KeyValuePair<string, string>), typeof(int) }) && Clean(list, i, 1)).ToArray();
        if (matches.Length != 1) return false;
        Call(list[matches[0]], replacement);
        return true;
    }

    internal static bool Condition(List<CodeInstruction> list, Type condition)
    {
        var getter = condition.GetProperty("CurrentValues", BindingFlags.Public | BindingFlags.Instance)?.GetMethod;
        if (getter == null || !typeof(IReadOnlySet<string>).IsAssignableFrom(getter.ReturnType)) return false;
        Type predicate = typeof(Func<string, bool>);
        var matches = new List<int>();
        for (int i = 0; i + 3 < list.Count; i++)
        {
            if (list[i].opcode == OpCodes.Ldarg_0 &&
                list[i + 1].opcode == OpCodes.Ldftn && list[i + 1].operand is MethodInfo lambda &&
                lambda.DeclaringType == condition && !lambda.IsStatic && lambda.Name.StartsWith("<UpdateContext>b__", StringComparison.Ordinal) &&
                lambda.ReturnType == typeof(bool) && lambda.GetParameters().Select(p => p.ParameterType).SequenceEqual(new[] { typeof(string) }) &&
                list[i + 2].opcode == OpCodes.Newobj && list[i + 2].operand is ConstructorInfo ctor && ctor.DeclaringType == predicate &&
                IsGenericCall(list[i + 3], "Any", 2, typeof(string)) && Clean(list, i + 1, 3))
                matches.Add(i);
        }
        if (matches.Count != 1) return false;
        int at = matches[0];
        // Force the open getter to be constructible before touching any IL.
        var op = Op(nameof(CpEvaluationOps.AnyCondition)).MakeGenericMethod(condition, getter.ReturnType);
        _ = getter.CreateDelegate(typeof(Func<,>).MakeGenericType(condition, getter.ReturnType));
        Nop(list[at + 1]); Nop(list[at + 2]); Call(list[at + 3], op);
        return true;
    }

    private static int LocalIndex(CodeInstruction c, bool store)
    {
        OpCode[] shortForms = store ? [OpCodes.Stloc_0, OpCodes.Stloc_1, OpCodes.Stloc_2, OpCodes.Stloc_3]
                                   : [OpCodes.Ldloc_0, OpCodes.Ldloc_1, OpCodes.Ldloc_2, OpCodes.Ldloc_3];
        int n = Array.IndexOf(shortForms, c.opcode);
        if (n >= 0) return n;
        if (store ? c.opcode != OpCodes.Stloc && c.opcode != OpCodes.Stloc_S :
                    c.opcode != OpCodes.Ldloc && c.opcode != OpCodes.Ldloc_S) return -1;
        return c.operand switch { LocalVariableInfo v => v.LocalIndex, byte b => b, sbyte b => b, int i => i, short i => i, _ => -1 };
    }

    private static int OperandLocalIndex(object? operand) => operand switch
    { LocalVariableInfo v => v.LocalIndex, byte b => b, sbyte b => b, int i => i, short i => i, _ => -1 };

    internal static bool TokenJoin(List<CodeInstruction> list, ILGenerator generator, MethodBase original)
    {
        var locals = original.GetMethodBody()?.LocalVariables;
        if (locals == null) return false;
        var matches = new List<(int Array, int Store, int Load, int Join)>();
        for (int i = 0; i + 1 < list.Count; i++)
        {
            if (!IsGenericCall(list[i], "ToArray", 1, typeof(string)) || !Clean(list, i, 2)) continue;
            int index = LocalIndex(list[i + 1], true);
            if (index < 0 || index >= locals.Count || locals[index].LocalType != typeof(string[])) continue;
            // Require a single read and single write, with no address taking.
            if (list.Count(c => LocalIndex(c, true) == index || LocalIndex(c, false) == index) != 2 ||
                list.Any(c => (c.opcode == OpCodes.Ldloca || c.opcode == OpCodes.Ldloca_S) && OperandLocalIndex(c.operand) == index)) continue;
            for (int j = i + 2; j + 2 < list.Count && j <= i + 8; j++)
                if (list[j].opcode == OpCodes.Ldstr && Equals(list[j].operand, ", ") &&
                    LocalIndex(list[j + 1], false) == index && IsCall(list[j + 2], typeof(string), "Join", 2) &&
                    ((MethodInfo)list[j + 2].operand).GetParameters()[1].ParameterType == typeof(string[]) &&
                    Clean(list, i, j + 3 - i))
                    matches.Add((i, i + 1, j + 1, j + 2));
        }
        if (matches.Count != 1) return false;
        var m = matches[0];
        // Retype only the two matched accesses, never the original local signature.
        LocalBuilder sequence = generator.DeclareLocal(typeof(IEnumerable<string>));
        Nop(list[m.Array]);
        list[m.Store].opcode = OpCodes.Stloc; list[m.Store].operand = sequence;
        // The separator is the verified literal; the helper emits that same separator.
        Nop(list[m.Load - 1]);
        list[m.Load].opcode = OpCodes.Ldloc; list[m.Load].operand = sequence;
        Call(list[m.Join], Op(nameof(CpEvaluationOps.JoinValues)));
        return true;
    }

    internal static bool Pending(List<CodeInstruction> list, Type patch, MethodBase original)
    {
        var matches = Enumerable.Range(0, list.Count).Where(i => IsGenericCall(list[i], "Contains", 2, patch)).ToArray();
        // CP.UpdateContext has exactly one such call: its local wasPending array.
        if (matches.Length != 1 || matches[0] < 2 || !Clean(list, matches[0], 1)) return false;
        int at = matches[0], index = LocalIndex(list[at - 2], false);
        var locals = original.GetMethodBody()?.LocalVariables;
        if (locals == null || index < 0 || index >= locals.Count || locals[index].LocalType != patch.MakeArrayType()) return false;
        int stores = 0;
        for (int i = 0; i < list.Count; i++)
        {
            if ((list[i].opcode == OpCodes.Ldloca || list[i].opcode == OpCodes.Ldloca_S) && OperandLocalIndex(list[i].operand) == index) return false;
            if (LocalIndex(list[i], true) != index) continue;
            if (i < 2 || i >= at || !IsGenericCall(list[i - 1], "ToArray", 1, patch) ||
                list[i - 2].opcode != OpCodes.Ldfld || list[i - 2].operand is not FieldInfo field ||
                field.Name != "PendingPatches" || field.DeclaringType != original.DeclaringType) return false;
            stores++;
        }
        if (stores != 1 || list.Count(c => LocalIndex(c, false) == index) != 1) return false;
        Call(list[at], Op(nameof(CpEvaluationOps.PendingContains)).MakeGenericMethod(patch));
        return true;
    }

    internal static bool Loaders(List<CodeInstruction> list, Type patch, Type load)
    {
        var matches = Enumerable.Range(0, Math.Max(0, list.Count - 1)).Where(i =>
            IsGenericCall(list[i], "Where", 2, patch) &&
            ((MethodInfo)list[i].operand).GetParameters()[1].ParameterType == typeof(Func<,>).MakeGenericType(patch, typeof(bool)) &&
            IsGenericCall(list[i + 1], "OfType", 1, load) && Clean(list, i, 2)).ToArray();
        if (matches.Length != 1) return false;
        Nop(list[matches[0]]);
        Call(list[matches[0] + 1], Op(nameof(CpEvaluationOps.FilterLoaders)).MakeGenericMethod(patch, load));
        return true;
    }
}

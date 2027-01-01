using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;

// Test-only compiler IL reader. Harmony's inspector needs Android MonoMod runtime
// dependencies, which are intentionally not shipped to the desktop test runner.
// Resolve CLR member tokens directly; mark branches and exception boundaries so
// that guarded transforms see the same conservative control-flow boundaries.
internal static class FixtureInstructions
{
    private static readonly Dictionary<ushort, OpCode> Codes = typeof(OpCodes).GetFields(BindingFlags.Public | BindingFlags.Static)
        .Where(f => f.FieldType == typeof(OpCode)).Select(f => (OpCode)f.GetValue(null)!)
        .GroupBy(c => unchecked((ushort)c.Value)).ToDictionary(g => g.Key, g => g.First());

    internal static List<CodeInstruction> Read(MethodBase method)
    {
        var body = method.GetMethodBody()!;
        byte[] bytes = body.GetILAsByteArray()!;
        var generator = new DynamicMethod("labels", typeof(void), Type.EmptyTypes).GetILGenerator();
        var result = new List<CodeInstruction>();
        var offsets = new Dictionary<int, CodeInstruction>();
        var targets = new HashSet<int>();
        int position = 0;
        int I4() { int v = BitConverter.ToInt32(bytes, position); position += 4; return v; }
        long I8() { long v = BitConverter.ToInt64(bytes, position); position += 8; return v; }
        int U2() { int v = BitConverter.ToUInt16(bytes, position); position += 2; return v; }
        int ShortBranch() { int delta = unchecked((sbyte)bytes[position++]); return position + delta; }
        int LongBranch() { int delta = I4(); return position + delta; }
        int[] Switch()
        {
            int count = I4();
            var deltas = new int[count];
            for (int i = 0; i < count; i++) deltas[i] = I4();
            int end = position;
            return deltas.Select(delta => end + delta).ToArray();
        }
        for (; position < bytes.Length;)
        {
            int offset = position;
            ushort code = bytes[position++];
            if (code == 0xFE) code = (ushort)(0xFE00 | bytes[position++]);
            OpCode op = Codes[code];
            object? operand = op.OperandType switch
            {
                OperandType.InlineNone => null,
                OperandType.ShortInlineI => unchecked((sbyte)bytes[position++]),
                OperandType.InlineI => I4(),
                OperandType.InlineI8 => I8(),
                OperandType.ShortInlineR => BitConverter.Int32BitsToSingle(I4()),
                OperandType.InlineR => BitConverter.Int64BitsToDouble(I8()),
                OperandType.ShortInlineVar => bytes[position++],
                OperandType.InlineVar => U2(),
                OperandType.InlineString => method.Module.ResolveString(I4()),
                OperandType.InlineField or OperandType.InlineMethod or OperandType.InlineType or OperandType.InlineTok
                    => method.Module.ResolveMember(I4(), method.DeclaringType?.GetGenericArguments(), method is MethodInfo mi ? mi.GetGenericArguments() : Type.EmptyTypes),
                OperandType.InlineSig => method.Module.ResolveSignature(I4()),
                OperandType.ShortInlineBrTarget => ShortBranch(),
                OperandType.InlineBrTarget => LongBranch(),
                OperandType.InlineSwitch => Switch(),
                _ => throw new NotSupportedException(op.OperandType.ToString())
            };
            if (op.OperandType is OperandType.ShortInlineBrTarget or OperandType.InlineBrTarget) targets.Add((int)operand!);
            else if (op.OperandType == OperandType.InlineSwitch) targets.UnionWith((int[])operand!);
            var instruction = new CodeInstruction(op, operand);
            result.Add(instruction);
            offsets.Add(offset, instruction);
        }
        foreach (var clause in body.ExceptionHandlingClauses)
        {
            targets.Add(clause.TryOffset);
            targets.Add(clause.TryOffset + clause.TryLength);
            targets.Add(clause.HandlerOffset);
            targets.Add(clause.HandlerOffset + clause.HandlerLength);
            if (clause.Flags == ExceptionHandlingClauseOptions.Filter) targets.Add(clause.FilterOffset);
        }
        foreach (int target in targets)
            if (offsets.TryGetValue(target, out var instruction)) instruction.labels.Add(generator.DefineLabel());
        return result;
    }
}

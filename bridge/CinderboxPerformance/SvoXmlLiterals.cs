using System.Reflection;
using System.Reflection.Emit;

namespace CinderboxPerformance;

internal static class SvoXmlLiterals
{
    private static readonly Dictionary<ushort, OpCode> Codes = typeof(OpCodes).GetFields(BindingFlags.Public | BindingFlags.Static)
        .Where(f => f.FieldType == typeof(OpCode)).Select(f => (OpCode)f.GetValue(null)!)
        .GroupBy(c => unchecked((ushort)c.Value)).ToDictionary(g => g.Key, g => g.First());

    // Decode instruction boundaries, not arbitrary occurrences of 0x72 in
    // operands. A malformed/unrecognized body yields no candidate names.
    internal static bool Calls(MethodBase method, MethodInfo first, MethodInfo second)
    {
        try
        {
            byte[]? il = method.GetMethodBody()?.GetILAsByteArray();
            if (il == null || il.Length > 1024 * 1024) return false;
            bool found = false;
            for (int p = 0; p < il.Length;)
            {
                ushort code = il[p++];
                if (code == 0xfe) code = (ushort)(0xfe00 | il[p++]);
                if (!Codes.TryGetValue(code, out var op)) return false;
                int size = op.OperandType switch
                {
                    OperandType.InlineNone => 0,
                    OperandType.ShortInlineBrTarget or OperandType.ShortInlineI or OperandType.ShortInlineVar => 1,
                    OperandType.InlineVar => 2,
                    OperandType.InlineI8 or OperandType.InlineR => 8,
                    OperandType.InlineSwitch => checked(4 + 4 * BitConverter.ToInt32(il, p)),
                    _ => 4
                };
                if (size < 0 || p + (long)size > il.Length) return false;
                if (op == OpCodes.Call)
                {
                    var target = method.Module.ResolveMethod(BitConverter.ToInt32(il, p));
                    if (Equals(target, first) || Equals(target, second)) found = true;
                }
                p += size;
            }
            return found;
        }
        catch { return false; }
    }

    internal static string[] Read(MethodBase method)
    {
        try
        {
            byte[]? il = method.GetMethodBody()?.GetILAsByteArray();
            if (il == null || il.Length > 1024 * 1024) return [];
            var result = new List<string>();
            for (int p = 0; p < il.Length;)
            {
                ushort code = il[p++];
                if (code == 0xfe) code = (ushort)(0xfe00 | il[p++]);
                if (!Codes.TryGetValue(code, out var op)) return [];
                int size = op.OperandType switch
                {
                    OperandType.InlineNone => 0,
                    OperandType.ShortInlineBrTarget or OperandType.ShortInlineI or OperandType.ShortInlineVar => 1,
                    OperandType.InlineVar => 2,
                    OperandType.InlineI8 or OperandType.InlineR => 8,
                    OperandType.InlineSwitch => checked(4 + 4 * BitConverter.ToInt32(il, p)),
                    _ => 4
                };
                if (size < 0 || p + (long)size > il.Length) return [];
                if (op == OpCodes.Ldstr && result.Count < 8192)
                    result.Add(method.Module.ResolveString(BitConverter.ToInt32(il, p)));
                p += size;
            }
            return result.ToArray();
        }
        catch { return []; }
    }
}

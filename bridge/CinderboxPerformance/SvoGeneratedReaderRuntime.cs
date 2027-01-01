using System.Reflection;
using System.Reflection.Emit;
using System.Xml.Serialization;
using HarmonyLib;

namespace CinderboxPerformance;

// Only rewrite the exact generated reader call sites that immediately cast
// the result to the concrete element array. No change to XML parsing or data.
internal sealed class SvoGeneratedReaderRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO02HF03";
    private readonly Harmony harmony = new(Owner);
    private readonly HashSet<MethodBase> targets = [];
    private static SvoGeneratedReaderRuntime? active;
    private readonly MethodInfo grow, shrink;
    private int sites, inspected, refused;
    private SvoGeneratedReaderRuntime(MethodInfo grow, MethodInfo shrink) { this.grow = grow; this.shrink = shrink; }
    internal static SvoGeneratedReaderRuntime? Create()
    {
        if (active != null) return null;
        try
        {
            const BindingFlags flags = BindingFlags.Instance | BindingFlags.NonPublic;
            var grow = typeof(XmlSerializationReader).GetMethod("EnsureArrayIndex", flags, null, [typeof(Array), typeof(int), typeof(Type)], null);
            var shrink = typeof(XmlSerializationReader).GetMethod("ShrinkArray", flags, null, [typeof(Array), typeof(int), typeof(Type), typeof(bool)], null);
            if (grow?.ReturnType != typeof(Array) || shrink?.ReturnType != typeof(Array) ||
                !NativeShape(grow, 2) || !NativeShape(shrink, 2)) return null;
            return active = new(grow, shrink);
        }
        catch { return null; }
    }
    private static bool NativeShape(MethodInfo method, int allocations)
    {
        if (CpHookOwnership.HasForeign(method, Owner)) return false;
        var il = PatchProcessor.GetOriginalInstructions(method);
        var create = typeof(Array).GetMethod(nameof(Array.CreateInstance), [typeof(Type), typeof(int)]);
        var copy = typeof(Array).GetMethod(nameof(Array.Copy), [typeof(Array), typeof(Array), typeof(int)]);
        // The native helper consists only of branches, array length, arithmetic,
        // allocation and copy. Refuse added calls, fields or exception regions.
        var calls = il.Where(i => i.opcode == OpCodes.Call || i.opcode == OpCodes.Callvirt).ToArray();
        return calls.Count(i => Equals(i.operand, create)) == allocations &&
            calls.Count(i => Equals(i.operand, copy)) == 1 &&
            calls.All(i => Equals(i.operand, create) || Equals(i.operand, copy) ||
                Equals(i.operand, typeof(Array).GetProperty(nameof(Array.Length))!.GetMethod)) &&
            il.All(i => i.blocks.Count == 0 && i.opcode != OpCodes.Stfld && i.opcode != OpCodes.Stsfld);
    }
    // Background metadata-only pre-screen; never inspect Harmony or patch here.
    internal bool Candidate(MethodInfo method) => SvoXmlLiterals.Calls(method, grow, shrink);

    // Dedicated title publication callback only. The transpiler verifies the
    // actual IL shape and current ownership again at installation.
    internal void InstallCandidate(MethodInfo method)
    {
        if (inspected >= 256 || targets.Count >= 64 || method.DeclaringType?.Namespace != "Microsoft.Xml.Serialization.GeneratedAssembly" ||
            !typeof(XmlSerializationReader).IsAssignableFrom(method.DeclaringType) || CpHookOwnership.HasForeign(method, Owner)) return;
        inspected++;
        try
        {
            if (!targets.Add(method)) return;
            int before = sites;
            harmony.Patch(method, transpiler: new HarmonyMethod(typeof(SvoGeneratedReaderRuntime), nameof(Rewrite)));
            if (sites == before) { harmony.Unpatch(method, HarmonyPatchType.All, Owner); targets.Remove(method); }
        }
        catch { refused++; if (targets.Remove(method)) try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { } }
    }
    private static Array Grow<T>(XmlSerializationReader _, Array? array, int index, Type type) => SvoTypedArrays.Grow<T>(array, index, type);
    private static Array? Shrink<T>(XmlSerializationReader _, Array? array, int length, Type type, bool nullable) => SvoTypedArrays.Shrink<T>(array, length, type, nullable);
    private static IEnumerable<CodeInstruction> Rewrite(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var list = instructions.Select(i => new CodeInstruction(i)).ToList();
        var r = active;
        if (r == null || !r.targets.Contains(__originalMethod) || CpHookOwnership.HasForeign(__originalMethod, Owner) ||
            CpHookOwnership.HasForeign(r.grow, Owner) || CpHookOwnership.HasForeign(r.shrink, Owner)) return list;
        var fromHandle = typeof(Type).GetMethod(nameof(Type.GetTypeFromHandle), [typeof(RuntimeTypeHandle)]);
        for (int i = 3; i + 1 < list.Count; i++)
        {
            bool isGrow = Equals(list[i].operand, r.grow);
            if (!isGrow && !Equals(list[i].operand, r.shrink)) continue;
            if (list[i].opcode != OpCodes.Call || list[i].blocks.Count != 0 || list[i+1].opcode != OpCodes.Castclass ||
                list[i+1].operand is not Type array || !array.IsSZArray) continue;
            int type = i - (isGrow ? 2 : 3);
            if (list[type].opcode != OpCodes.Ldtoken || list[type].operand is not Type element ||
                array.GetElementType() != element || element.ContainsGenericParameters ||
                list[type+1].opcode != OpCodes.Call || !Equals(list[type+1].operand, fromHandle)) continue;
            if (!isGrow && list[i-1].opcode != OpCodes.Ldc_I4_0 && list[i-1].opcode != OpCodes.Ldc_I4_1) continue;
            list[i].operand = typeof(SvoGeneratedReaderRuntime).GetMethod(isGrow ? nameof(Grow) : nameof(Shrink), BindingFlags.Static | BindingFlags.NonPublic)!.MakeGenericMethod(element);
            r.sites++;
        }
        return list;
    }
    internal object Report() => new { inspected, patched = targets.Count, sites, refused };
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var method in targets) try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
    }
}

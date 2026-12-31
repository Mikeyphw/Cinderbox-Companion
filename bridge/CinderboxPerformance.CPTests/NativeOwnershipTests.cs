using CinderboxPerformance;
using System.Reflection;
using System.Reflection.Emit;

internal static class NativeOwnershipTests
{
    internal static void Run()
    {
        static void Check(bool ok, string reason) { if (!ok) throw new Exception(reason); }
        var assembly = AssemblyBuilder.DefineDynamicAssembly(new AssemblyName("NativeOwnershipFixture"), AssemblyBuilderAccess.Run);
        var module = assembly.DefineDynamicModule("Fixture");
        var slots = CpNativeOwnership.Slots;
        var methods = new List<MethodBase>();
        foreach (var group in slots.GroupBy(s => s.Type))
        {
            var type = module.DefineType(group.Key, TypeAttributes.Public);
            foreach (var slot in group)
            {
                var parameters = Enumerable.Repeat(typeof(object), slot.Parameters).ToArray();
                if (slot.Method == ".ctor")
                {
                    var ctor = type.DefineConstructor(MethodAttributes.Public, CallingConventions.Standard, parameters);
                    var il = ctor.GetILGenerator();
                    il.Emit(OpCodes.Ldarg_0);
                    il.Emit(OpCodes.Call, typeof(object).GetConstructor(Type.EmptyTypes)!);
                    il.Emit(OpCodes.Ret);
                }
                else
                    type.DefineMethod(slot.Method, MethodAttributes.Public, typeof(void), parameters).GetILGenerator().Emit(OpCodes.Ret);
            }
            var runtime = type.CreateType()!;
            foreach (var slot in group)
                methods.Add(slot.Method == ".ctor" ? runtime.GetConstructors().Single() : runtime.GetMethod(slot.Method)!);
        }
        var actualAssembly = methods[0].Module.Assembly;
        Check(CpNativeOwnership.ValidateTargets(actualAssembly, methods.AsEnumerable().Reverse().ToArray(), out var targets), "exact complete target set accepted");
        Check(targets.Length == 7 && targets[0].Name == ".ctor", "canonical slot ordering");
        var duplicate = targets.ToArray(); duplicate[0] = duplicate[1];
        Check(!CpNativeOwnership.ValidateTargets(actualAssembly, duplicate, out _), "duplicate target refused");
        Check(!CpNativeOwnership.ValidateTargets(actualAssembly, targets[..6], out _), "partial target set refused");
        Check(!CpNativeOwnership.ValidateTargets(typeof(string).Assembly, targets, out _), "foreign module refused");
        foreach (var slot in slots)
        {
            Check(CpNativeOwnership.MatchesShape(slot, slot.Prefix, slot.Postfix, false), "exact slot shape");
            Check(!CpNativeOwnership.MatchesShape(slot, "foreign", slot.Postfix, false), "foreign prefix refused");
            Check(!CpNativeOwnership.MatchesShape(slot, slot.Prefix, slot.Postfix, true), "transpiler/finalizer refused");
        }
        var image = slots[6];
        Check(!CpNativeOwnership.MatchesShape(image, image.Prefix, null, false), "image pair must stay together");
        Check(!CpNativeOwnership.MatchesRegistration(targets, targets[1], typeof(NativeOwnershipTests).GetMethod(nameof(Run), BindingFlags.Static | BindingFlags.NonPublic), null, false, Guid.Empty), "foreign method refused");
        // Exercise the exact complete preflight, including late-registration
        // ordering, duplicate/partial image pair refusal and foreign preservation.
        var ultraAssembly = AssemblyBuilder.DefineDynamicAssembly(new AssemblyName("UltraSmooth"), AssemblyBuilderAccess.Run);
        var ultraType = ultraAssembly.DefineDynamicModule("Optimizer").DefineType(CpNativeOwnership.UltraType, TypeAttributes.Public | TypeAttributes.Abstract | TypeAttributes.Sealed);
        foreach (var name in slots.SelectMany(x => new[] { x.Prefix, x.Postfix }).Where(x => x != null).Append("Unexpected_Prefix").Distinct())
            ultraType.DefineMethod(name!, MethodAttributes.Public | MethodAttributes.Static, typeof(void), Type.EmptyTypes).GetILGenerator().Emit(OpCodes.Ret);
        var optimizer = ultraType.CreateType()!;
        var mvid = optimizer.Module.ModuleVersionId;
        var snapshot = new List<CpNativeReconciliation.Registration>();
        for (int i = 0; i < targets.Length; i++)
        {
            if (slots[i].Prefix != null) snapshot.Add(new(targets[i], optimizer.GetMethod(slots[i].Prefix!)!, "prefix"));
            if (slots[i].Postfix != null) snapshot.Add(new(targets[i], optimizer.GetMethod(slots[i].Postfix!)!, "postfix"));
        }
        var foreign = new CpNativeReconciliation.Registration(targets[4], typeof(NativeOwnershipTests).GetMethod(nameof(Run), BindingFlags.Static | BindingFlags.NonPublic)!, "prefix");
        snapshot.Add(foreign);
        Check(CpNativeReconciliation.TryPlan(targets, snapshot, mvid, out var plan, out _), "complete qualified registration plan");
        Check(plan.Length == 8 && plan[0].Target == targets[6] && plan[^1].Target == targets[0] && !plan.Contains(foreign), "dependency order / unrelated owner retained");
        var missing = snapshot.Where(p => p.Method.Name != image.Postfix).ToArray();
        Check(!CpNativeReconciliation.TryPlan(targets, missing, mvid, out plan, out _) && plan.Length == 0, "incomplete image pair refuses whole plan");
        Check(!CpNativeReconciliation.TryPlan(targets, snapshot.Append(snapshot[0]).ToArray(), mvid, out plan, out _) && plan.Length == 0, "duplicate registration refuses whole plan");
        Check(!CpNativeReconciliation.TryPlan(targets, snapshot.Append(new(targets[0], optimizer.GetMethod("Unexpected_Prefix")!, "prefix")).ToArray(), mvid, out plan, out _) && plan.Length == 0, "late unknown hook refuses entire plan");
        Check(CpNativeReconciliation.TryPlan(targets, snapshot, Guid.Empty, out plan, out _) && plan.Length == 0, "unqualified Ultra Smooth stays native");
        Console.WriteLine("CP-F07 startup reconciliation contracts passed.");
        var config = new PerformanceConfig();
        var copy = config.Copy(); copy.NativeContentPatcherInterop = false;
        Check(config.NativeContentPatcherInterop && !config.SameRestartOptions(copy), "independent restart-only preference");
        Console.WriteLine("CP-F06 native ownership contracts passed.");
    }
}

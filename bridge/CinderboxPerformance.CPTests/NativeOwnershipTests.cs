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
        var config = new PerformanceConfig();
        var copy = config.Copy(); copy.NativeContentPatcherInterop = false;
        Check(config.NativeContentPatcherInterop && !config.SameRestartOptions(copy), "independent restart-only preference");
        Console.WriteLine("CP-F06 native ownership contracts passed.");
    }
}

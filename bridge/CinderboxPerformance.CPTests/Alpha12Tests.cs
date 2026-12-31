using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;
using CinderboxPerformance;

internal static class Alpha12Tests
{
    private static void Check(bool value, string message) { if (!value) throw new Exception(message); }
    private static int NativeQuery(IEnumerable<int> values, Func<int, bool> predicate) => values.Where(predicate).FirstOrDefault();
    internal static void Run()
    {
        var adaptive = new ScoRecent<object>(2, 64, 8);
        for (int i = 0; i < 8; i++) adaptive.Put(i.ToString(), new object(), 8);
        Check(Enumerable.Range(0, 8).All(i => adaptive.TryGet(i.ToString(), out _)), "adaptive entries grow inside byte cap");
        adaptive.Put("next", new object(), 8);
        Check(!adaptive.TryGet("0", out _) && adaptive.TryGet("next", out _), "adaptive LRU enforces byte cap");
        var memo = new ScoValueMemo(2);
        var provider = new object(); var other = new object(); var old = new object(); var next = new object();
        var result = new object();
        memo.Put(provider, old, result);
        Check(memo.TryGet(provider, old, out var hit) && ReferenceEquals(result, hit), "same provider/snapshot");
        Check(!memo.TryGet(provider, next, out _) && !memo.TryGet(other, old, out _), "dynamic dependencies and provider identity");
        memo.Put(provider, next, next);
        memo.Put(other, old, result);
        Check(!memo.TryGet(other, old, out _), "bounded immutable snapshot memo");
        memo.PutCondition(old, next, false);
        Check(memo.TryCondition(old, next, out bool match) && !match && !memo.TryCondition(next, old, out _), "false condition replay and ordering");
        Check(!new ScoValueMemo().TryGet(provider, old, out _), "scope isolation");

        var grown = (int[])SvoTypedArrays.Grow<int>(null, 0, typeof(int));
        Check(grown.Length == 32, "native initial sizing");
        grown[31] = 7;
        Check(ReferenceEquals(grown, SvoTypedArrays.Grow<int>(grown, 31, typeof(int))), "native identity while capacity sufficient");
        var expanded = (int[])SvoTypedArrays.Grow<int>(grown, 32, typeof(int));
        Check(expanded.Length == 64 && expanded[31] == 7, "native growth and copy");
        Check(SvoTypedArrays.Shrink<int>(null, 0, typeof(int), true) == null &&
            ((int[])SvoTypedArrays.Shrink<int>(null, 0, typeof(int), false)!).Length == 0, "nullable and empty arrays");
        var shrunk = (int[])SvoTypedArrays.Shrink<int>(expanded, 32, typeof(int), false)!;
        Check(shrunk.Length == 32 && shrunk[31] == 7 && ReferenceEquals(shrunk, SvoTypedArrays.Shrink<int>(shrunk, 32, typeof(int), false)), "native shrink, copy and identity");

        var target = typeof(Alpha12Tests).GetMethod(nameof(NativeQuery), BindingFlags.Static | BindingFlags.NonPublic)!;
        var il = FixtureInstructions.Read(target);
        Check(SvoWorldRuntime.Fuse(il) == 1 && il.Any(i => i.operand is MethodInfo m && m.Name == "FirstOrDefault" && m.GetParameters().Length == 2), "native query fuse");
        Check(SvoWorldRuntime.Fuse(il) == 0, "no double fuse");
        var unsafeIl = FixtureInstructions.Read(target);
        unsafeIl.Single(i => i.operand is MethodInfo m && m.Name == "FirstOrDefault").labels.Add(new DynamicMethod("label", typeof(void), Type.EmptyTypes).GetILGenerator().DefineLabel());
        Check(SvoWorldRuntime.Fuse(unsafeIl) == 0, "branch target refuses rewrite");
        Console.WriteLine("Alpha.12 snapshot memo, XML typed arrays and world query IL fixtures passed.");
    }
}

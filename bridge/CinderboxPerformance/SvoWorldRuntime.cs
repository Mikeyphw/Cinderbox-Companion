using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;

namespace CinderboxPerformance;

// Fuse only native LINQ filter/terminal pairs in the desktop load methods.
// Existing PBS/SpaceCore lifecycle hooks continue to run unchanged. No index
// of live locations, object copying, or changes to world reconstruction order.
internal sealed class SvoWorldRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO04HF01";
    private readonly Harmony harmony = new(Owner);
    private readonly HashSet<MethodBase> targets = [];
    private readonly List<string> refused = [];
    private static SvoWorldRuntime? active;
    private int sites;
    internal static SvoWorldRuntime? Install()
    {
        if (active != null) return null;
        var r = new SvoWorldRuntime();
        try
        {
            var game = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "Stardew Valley");
            if (game == null) return null;
            active = r;
            const BindingFlags flags = BindingFlags.Static | BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
            foreach (var (typeName, name) in new[] {
                ("StardewValley.SaveGame", "loadDataToLocations"), ("StardewValley.Game1", "loadForNewGame"),
                ("StardewValley.GameLocation", "reloadMap"), ("StardewValley.GameLocation", "loadMap"),
                ("StardewValley.GameLocation", "DayUpdate"), ("StardewValley.Game1", "newDayAfterFade"),
                ("StardewValley.Game1", "_newDayAfterFade"), ("StardewValley.Game1", "updateLocations") })
            {
                var methods = game.GetType(typeName)?.GetMethods(flags).Where(m => m.Name == name && !m.IsGenericMethod && m.GetMethodBody() != null).ToArray();
                if (methods?.Length != 1) { r.refused.Add(name + ": unavailable"); continue; }
                var method = methods[0];
                r.Add(method);
                // Iterator bodies contain the actual world/day work, not
                // just the factory which creates the enumerator.
                var iterator = method.GetCustomAttribute<System.Runtime.CompilerServices.IteratorStateMachineAttribute>()?.StateMachineType;
                var move = iterator?.GetMethod("MoveNext", flags, null, Type.EmptyTypes, null);
                if (move?.GetMethodBody() != null) r.Add(move);
            }
            return r;
        }
        catch { r.Stop(); return null; }
    }
    private static bool ForeignTranspiler(MethodBase method) =>
        Harmony.GetPatchInfo(method)?.Transpilers.Any(p => p.owner != Owner) == true;
    private void Add(MethodInfo method)
    {
        try
        {
            if (ForeignTranspiler(method)) { refused.Add(method.Name + ": foreign transpiler"); return; }
            var probe = PatchProcessor.GetOriginalInstructions(method);
            if (Fuse(probe) == 0) { refused.Add(method.Name + ": no qualified LINQ pairs"); return; }
            targets.Add(method);
            harmony.Patch(method, transpiler: new HarmonyMethod(typeof(SvoWorldRuntime), nameof(Rewrite)));
        }
        catch { targets.Remove(method); try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { } refused.Add(method.Name + ": patch refused"); }
    }
    private static IEnumerable<CodeInstruction> Rewrite(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var list = instructions.Select(i => new CodeInstruction(i)).ToList();
        if (active is { } r && r.targets.Contains(__originalMethod) && !ForeignTranspiler(__originalMethod))
            r.sites += Fuse(list);
        return list;
    }
    internal static int Fuse(List<CodeInstruction> list)
    {
        int count = 0;
        for (int i = 0; i + 1 < list.Count; i++)
        {
            // Only exact Enumerable.Where<T>(IEnumerable<T>, Func<T,bool>)
            // followed immediately by a terminal with no predicate.
            if (list[i].opcode != OpCodes.Call || list[i+1].opcode != OpCodes.Call ||
                list[i].operand is not MethodInfo where || list[i+1].operand is not MethodInfo terminal ||
                where.DeclaringType != typeof(Enumerable) || terminal.DeclaringType != typeof(Enumerable) ||
                !where.IsGenericMethod || !terminal.IsGenericMethod || where.Name != "Where" ||
                terminal.Name is not ("FirstOrDefault" or "First" or "Any" or "Count" or "LongCount") ||
                where.GetParameters().Length != 2 || terminal.GetParameters().Length != 1 ||
                list[i].labels.Count != 0 || list[i+1].labels.Count != 0 || list[i].blocks.Count != 0 || list[i+1].blocks.Count != 0) continue;
            var element = where.GetGenericArguments()[0];
            if (!terminal.GetGenericArguments().SequenceEqual(new[] { element })) continue;
            var predicate = typeof(Func<,>).MakeGenericType(element, typeof(bool));
            if (where.GetParameters()[1].ParameterType != predicate) continue;
            var replacement = typeof(Enumerable).GetMethods(BindingFlags.Static | BindingFlags.Public)
                .Where(m => m.Name == terminal.Name && m.IsGenericMethodDefinition && m.GetGenericArguments().Length == 1)
                .Select(m => m.MakeGenericMethod(element))
                .SingleOrDefault(m => m.ReturnType == terminal.ReturnType &&
                    m.GetParameters().Select(p => p.ParameterType).SequenceEqual(where.GetParameters().Select(p => p.ParameterType)));
            if (replacement == null) continue;
            list[i].operand = replacement;
            list[i+1].opcode = OpCodes.Nop; list[i+1].operand = null; count++;
        }
        return count;
    }
    internal object Report() => new { sites, targets = targets.Select(m => m.DeclaringType?.FullName + "." + m.Name).ToArray(), refused = refused.ToArray() };
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

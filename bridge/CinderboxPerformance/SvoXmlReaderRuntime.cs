using System.Reflection;
using System.Reflection.Emit;
using System.Xml;
using HarmonyLib;

namespace CinderboxPerformance;

// Exact PBS CreateFastXmlReaderSettings still seeds its native names and
// sets every native reader option. Replace ONLY the allocation with a
// preseeded, unshared BCL NameTable if one is ready.
internal sealed class SvoXmlReaderRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO02HF02";
    private readonly Harmony harmony = new(Owner);
    private readonly SvoXmlNamePool pool = new();
    private readonly SvoSerializerRegistration? registration;
    private MethodInfo? settings;
    private static SvoXmlReaderRuntime? active;
    private bool installed;
    private SvoXmlReaderRuntime(SvoSerializerRegistration? registration) => this.registration = registration;
    private long Epoch => registration?.Generation ?? 0;

    internal static SvoXmlReaderRuntime? Install(Assembly pbs, SvoSerializerRegistration? registration)
    {
        if (active != null || pbs.ManifestModule.ModuleVersionId != SvoRuntime.PbsMvid) return null;
        var r = new SvoXmlReaderRuntime(registration);
        try
        {
            var patcher = pbs.GetType("PureBinarySave.Patches.SaveGamePatcher", true)!;
            r.settings = patcher.GetMethod("CreateFastXmlReaderSettings", BindingFlags.Static | BindingFlags.NonPublic, null, Type.EmptyTypes, null);
            if (r.settings?.ReturnType != typeof(XmlReaderSettings) || CpHookOwnership.HasForeign(r.settings, Owner)) return null;
            var seeds = patcher.GetField("_commonXmlNames", BindingFlags.Static | BindingFlags.NonPublic);
            if (seeds?.IsInitOnly == true && seeds.FieldType == typeof(string[]) && seeds.GetValue(null) is string[] names)
                r.pool.Observe(names, r.Epoch);
            active = r;
            r.harmony.Patch(r.settings, transpiler: new HarmonyMethod(typeof(SvoXmlReaderRuntime), nameof(Transpiler)));
            if (!r.installed) { r.Stop(); return null; }
            return r;
        }
        catch { r.Stop(); return null; }
    }
    private static IEnumerable<CodeInstruction> Transpiler(IEnumerable<CodeInstruction> instructions, MethodBase __originalMethod)
    {
        var original = instructions.ToList(); var r = active;
        if (r == null || CpHookOwnership.HasForeign(__originalMethod, Owner)) return original;
        var ctor = typeof(NameTable).GetConstructor(Type.EmptyTypes);
        var matches = original.Where(i => i.opcode == OpCodes.Newobj && Equals(i.operand, ctor)).ToArray();
        var setter = typeof(XmlReaderSettings).GetProperty(nameof(XmlReaderSettings.NameTable))!.SetMethod;
        if (matches.Length != 1 || original.Count(i => Equals(i.operand, setter) &&
            (i.opcode == OpCodes.Callvirt || i.opcode == OpCodes.Call)) != 1) return original;
        var candidate = original.Select(i => new CodeInstruction(i)).ToList();
        var change = candidate.Single(i => i.opcode == OpCodes.Newobj && Equals(i.operand, ctor));
        change.opcode = OpCodes.Call;
        change.operand = typeof(SvoXmlReaderRuntime).GetMethod(nameof(Take), BindingFlags.Static | BindingFlags.NonPublic)!;
        r.installed = true; return candidate;
    }
    private static NameTable Take()
    {
        var r = active;
        return r == null ? new NameTable() : r.pool.Take(r.Epoch);
    }
    internal void Observe(Type reader)
    {
        // Generated InitIDs contains the literal names assigned through the
        // reader's NameTable. Read metadata only, never invoke generated code.
        try
        {
            var method = reader.GetMethod("InitIDs", BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.DeclaredOnly);
            if (method != null) pool.Observe(SvoXmlLiterals.Read(method), Epoch);
        }
        catch { }
    }
    internal bool NeedsBuild => pool.NeedsBuild(Epoch);
    internal void BuildWorker(CancellationToken token) => pool.BuildStep(Epoch,256,token);
    internal object Report() => pool.Report();
    internal void Stop()
    {
        if (active == this) active = null;
        if (settings != null) try { harmony.Unpatch(settings, HarmonyPatchType.All, Owner); } catch { }
    }
}

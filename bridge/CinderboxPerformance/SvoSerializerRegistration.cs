using System.Reflection;
using System.Runtime.CompilerServices;
using System.Xml.Serialization;
using HarmonyLib;

namespace CinderboxPerformance;

// Observe the exact installed desktop SpaceCoreX assembly, not an API
// implementation inferred from a mod name or a version string.
internal sealed class SvoSerializerRegistration
{
    internal static readonly Guid SpaceCoreMvid = new("52bb332d-872c-4bb3-99c5-cdc6289f7d8c");
    private const string Owner = "Mikeyphw.CinderboxPerformance.SVO03HF02";
    private readonly Harmony harmony = new(Owner);
    private readonly List<MethodBase> targets = [];
    private readonly ConditionalWeakTable<XmlSerializer, object> seen = new();
    private readonly object gate = new();
    private readonly System.Collections.Concurrent.ConcurrentQueue<Assembly> generated = new();
    private readonly HashSet<Assembly> generatedSeen = [];
    private readonly HashSet<Assembly> generatedPending = [];
    private readonly FieldInfo? tempAssembly = typeof(XmlSerializer).GetField("_tempAssembly", BindingFlags.NonPublic | BindingFlags.Instance);
    private long queuedAssemblies;
    private static SvoSerializerRegistration? active;
    private long generation, registrations, serializers;

    internal static SvoSerializerRegistration? Install(bool enabled)
    {
        if (!enabled || active != null) return null;
        var r = new SvoSerializerRegistration();
        try
        {
            var sc = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "SpaceCore");
            if (sc?.ManifestModule.ModuleVersionId != SpaceCoreMvid) return null;
            const BindingFlags flags = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance;
            var register = sc.GetType("SpaceCore.Api", true)!.GetMethod("RegisterSerializerType", flags, null, [typeof(Type)], null);
            var create = sc.GetType("SpaceCore.Framework.SerializerManager", true)!.GetMethod("InitializeSerializer", flags,
                null, [typeof(Type), typeof(Type[])], null);
            if (register?.ReturnType != typeof(void) || create?.ReturnType != typeof(XmlSerializer) ||
                register.IsStatic || create.IsStatic) return null;
            // Observation only; UltraSmooth may observe this same API.
            active = r;
            r.Add(register, nameof(Registered));
            r.Add(create, nameof(Initialized));
            return r;
        }
        catch { r.Stop(); return null; }
    }
    private void Add(MethodBase target, string method)
    {
        targets.Add(target);
        harmony.Patch(target, postfix: new HarmonyMethod(typeof(SvoSerializerRegistration), method));
    }
    private static void Registered()
    {
        if (active is not { } r) return;
        Interlocked.Increment(ref r.registrations);
        Interlocked.Increment(ref r.generation);
    }
    private static void Initialized(XmlSerializer? __result)
    {
        var r = active; if (r == null || __result == null) return;
        try
        {
            lock (r.gate)
            {
                if (r.seen.TryGetValue(__result, out _)) return;
                r.seen.Add(__result, new object());
                Interlocked.Increment(ref r.serializers);
                Interlocked.Increment(ref r.generation);
                // Read only already-created serializer metadata. This covers
                // serializers created after initial assembly discovery.
                var temp = r.tempAssembly?.GetValue(__result);
                var assembly = temp?.GetType().GetField("_assembly", BindingFlags.NonPublic | BindingFlags.Instance)?.GetValue(temp) as Assembly;
                if (assembly == null && __result.GetType().Namespace == "Microsoft.Xml.Serialization.GeneratedAssembly")
                    assembly = __result.GetType().Assembly;
                if (assembly != null && !assembly.IsCollectible && (r.generatedSeen.Contains(assembly) || r.generatedSeen.Count < 64)
                    && r.generatedPending.Add(assembly))
                {
                    r.generatedSeen.Add(assembly); r.generated.Enqueue(assembly); Interlocked.Increment(ref r.queuedAssemblies);
                }
            }
        }
        catch { } // Never affect native registration or return value.
    }
    internal bool HasPending => !generated.IsEmpty;
    internal bool TryTakeAssembly(out Assembly? assembly)
    {
        lock (gate)
        {
            if (!generated.TryDequeue(out assembly)) return false;
            generatedPending.Remove(assembly); return true;
        }
    }
    internal long Generation => Interlocked.Read(ref generation);
    internal object Report() => new { mvid = SpaceCoreMvid.ToString(), generation = Generation, registrations, serializers, queuedAssemblies, pendingAssemblies = generated.Count };
    internal void Stop()
    {
        if (active == this) active = null;
        foreach (var target in targets) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}

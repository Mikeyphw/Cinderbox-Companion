using System.Diagnostics;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Xml.Serialization;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// JIT only, never create serializers or deserialize a save on a background
// thread. Discover already-generated native reader types on the title screen,
// then prepare at most one concrete, non-generic method per game tick.
internal sealed class SvoSerializerWarmup
{
    private readonly IModHelper helper;
    private readonly Func<int> gameMode;
    private readonly int titleMode;
    private readonly LinkedList<MethodInfo> pending = new();
    private readonly HashSet<RuntimeMethodHandle> queued = new();
    private readonly HashSet<Assembly> seen = new();
    private readonly HashSet<RuntimeMethodHandle> admitted = new();
    private readonly SvoInteropRuntime? interop;
    private readonly SvoSerializerRegistration? registration;
    private readonly SvoXmlReaderRuntime? xml;
    private readonly SvoGeneratedReaderRuntime? generated = SvoGeneratedReaderRuntime.Create();
    private long lateGenerations;
    private bool pendingDiscovery;
    private long observedGeneration = -1;
    private int ticks, prepared, failures, discovered, cooldown;
    private long elapsedTicks, maxTicks;
    private const int Limit = 768;

    private SvoSerializerWarmup(IModHelper helper, Func<int> mode, int titleMode, SvoInteropRuntime? interop, SvoSerializerRegistration? registration, SvoXmlReaderRuntime? xml)
    { this.helper = helper; gameMode = mode; this.titleMode = titleMode; this.interop = interop; this.registration = registration; this.xml = xml; }

    internal static SvoSerializerWarmup? Install(IModHelper helper, Assembly pbs, SvoInteropRuntime? interop, SvoSerializerRegistration? registration, SvoXmlReaderRuntime? xml)
    {
        if (pbs.ManifestModule.ModuleVersionId != SvoRuntime.PbsMvid || !RuntimeFeature.IsDynamicCodeCompiled) return null;
        try
        {
            var game = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "Stardew Valley");
            var gameType = game?.GetType("StardewValley.Game1");
            const BindingFlags flags = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
            var field = gameType?.GetField("gameMode", flags);
            var getter = gameType?.GetProperty("gameMode", flags)?.GetMethod;
            var title = gameType?.GetField("titleScreenGameMode", flags);
            if (title?.IsLiteral != true) return null;
            Func<int>? mode = null;
            if (getter?.IsStatic == true && getter.ReturnType == typeof(int))
                mode = getter.CreateDelegate<Func<int>>();
            else if (getter?.IsStatic == true && getter.ReturnType == typeof(byte))
            {
                var read = getter.CreateDelegate<Func<byte>>();
                mode = () => read();
            }
            else if (field?.IsStatic == true && (field.FieldType == typeof(int) || field.FieldType == typeof(byte)))
                mode = () => Convert.ToInt32(field.GetValue(null));
            if (mode == null) return null;
            var r = new SvoSerializerWarmup(helper, mode, Convert.ToInt32(title.GetRawConstantValue()), interop, registration, xml);
            helper.Events.GameLoop.UpdateTicked += r.Tick;
            return r;
        }
        catch { return null; }
    }

    private void Tick(object? sender, UpdateTickedEventArgs e)
    {
        if (Context.IsWorldReady) return;
        try
        {
            // Do not interpret "!IsWorldReady" as title: save loading also
            // has that state. Only an exact native title mode is admitted.
            if (gameMode() != titleMode) return;
            xml?.Tick();
            if (cooldown > 0) { cooldown--; return; }
            long generation = registration?.Generation ?? 0;
            bool changed = generation != observedGeneration;
            if (changed) { if (observedGeneration >= 0) lateGenerations += Math.Max(0, generation - observedGeneration); observedGeneration = generation; pendingDiscovery = true; }
            if (pendingDiscovery || ++ticks % 120 == 1)
            {
                long discoverStart = Stopwatch.GetTimestamp();
                pendingDiscovery = Discover();
                if (Stopwatch.GetTimestamp() - discoverStart > Stopwatch.Frequency / 250)
                { cooldown = 10; return; }
            }
            if (admitted.Count >= 4096 || pending.First is not { } next) return;
            var method = next.Value; pending.RemoveFirst(); queued.Remove(method.MethodHandle);
            long start = Stopwatch.GetTimestamp();
            try
            {
                generated?.Inspect(method);
                if (interop != null) interop.PrepareQualified(method.MethodHandle);
                else RuntimeHelpers.PrepareMethod(method.MethodHandle);
                prepared++;
                if (admitted.Count < 4096) admitted.Add(method.MethodHandle);
            }
            catch { failures++; }
            finally
            {
                long duration = Stopwatch.GetTimestamp() - start;
                elapsedTicks += duration; maxTicks = Math.Max(maxTicks, duration);
                if (duration > Stopwatch.Frequency / 250) cooldown = 10;
            }
        }
        catch { failures++; Stop(); }
    }

    private bool Discover()
    {
        // One candidate assembly per discovery interval; no file scans and no
        // triggering serializer creation or SpaceCore registration.
        if (seen.Count >= 64 || admitted.Count >= 4096) return false;
        Assembly? assembly = null;
        while (registration?.TryTakeAssembly(out assembly) == true && assembly != null && seen.Contains(assembly)) assembly = null;
        assembly ??= AppDomain.CurrentDomain.GetAssemblies().Reverse().FirstOrDefault(a =>
        {
            string name = a.GetName().Name ?? "";
            return !seen.Contains(a) && !a.IsCollectible &&
                (name == "Microsoft.GeneratedCode" || name.EndsWith(".XmlSerializers", StringComparison.Ordinal));
        });
        if (assembly == null) return false;
        seen.Add(assembly);
        try
        {
            var additions = new List<MethodInfo>();
            foreach (var type in assembly.GetTypes().Where(t =>
                typeof(XmlSerializationReader).IsAssignableFrom(t) && !t.IsAbstract && !t.ContainsGenericParameters &&
                t.Namespace == "Microsoft.Xml.Serialization.GeneratedAssembly"))
            {
                xml?.Observe(type);
                foreach (var method in type.GetMethods(BindingFlags.Instance | BindingFlags.Public |
                    BindingFlags.NonPublic | BindingFlags.DeclaredOnly)
                    .Where(m => m.Name.StartsWith("Read", StringComparison.Ordinal) && !m.IsAbstract &&
                        !m.ContainsGenericParameters && m.GetMethodBody() != null)
                    .OrderByDescending(m => m.Name.Contains("SaveGame", StringComparison.Ordinal)))
                {
                    if (additions.Count >= Limit) break;
                    if (admitted.Contains(method.MethodHandle) || !queued.Add(method.MethodHandle)) continue;
                    additions.Add(method); discovered++;
                }
            }
            // Newly registered serializer work takes priority. Drop only
            // queued (not yet prepared) old work to keep a hard queue bound.
            for (int i = additions.Count - 1; i >= 0; i--) pending.AddFirst(additions[i]);
            while (pending.Count > Limit)
            {
                queued.Remove(pending.Last!.Value.MethodHandle);
                pending.RemoveLast();
            }
        }
        catch { failures++; }
        return true;
    }

    internal object Report() => new { discovered, prepared, pending = pending.Count, failures, observedGeneration, lateGenerations, outstandingGenerations = Math.Max(0, (registration?.Generation ?? 0) - observedGeneration), discoveryPending = pendingDiscovery, generated = generated?.Report(), registration = registration?.Report(), xml = xml?.Report(),
        totalMs = elapsedTicks * 1000d / Stopwatch.Frequency, maxMethodMs = maxTicks * 1000d / Stopwatch.Frequency };
    internal void Stop() { helper.Events.GameLoop.UpdateTicked -= Tick; generated?.Stop(); }
}

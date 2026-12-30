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
    private readonly Queue<MethodInfo> pending = new();
    private readonly HashSet<Assembly> seen = new();
    private readonly HashSet<RuntimeMethodHandle> admitted = new();
    private readonly SvoInteropRuntime? interop;
    private int ticks, prepared, failures, discovered, cooldown;
    private long elapsedTicks, maxTicks;
    private const int Limit = 768;

    private SvoSerializerWarmup(IModHelper helper, Func<int> mode, int titleMode, SvoInteropRuntime? interop)
    { this.helper = helper; gameMode = mode; this.titleMode = titleMode; this.interop = interop; }

    internal static SvoSerializerWarmup? Install(IModHelper helper, Assembly pbs, SvoInteropRuntime? interop)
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
            var r = new SvoSerializerWarmup(helper, mode, Convert.ToInt32(title.GetRawConstantValue()), interop);
            helper.Events.GameLoop.UpdateTicked += r.Tick;
            return r;
        }
        catch { return null; }
    }

    private void Tick(object? sender, UpdateTickedEventArgs e)
    {
        if (Context.IsWorldReady || admitted.Count >= Limit && pending.Count == 0) return;
        try
        {
            // Do not interpret "!IsWorldReady" as title: save loading also
            // has that state. Only an exact native title mode is admitted.
            if (gameMode() != titleMode) return;
            if (cooldown > 0) { cooldown--; return; }
            if (++ticks % 120 == 1 && pending.Count == 0) Discover();
            if (!pending.TryDequeue(out var method)) return;
            long start = Stopwatch.GetTimestamp();
            try
            {
                if (interop != null) interop.PrepareQualified(method.MethodHandle);
                else RuntimeHelpers.PrepareMethod(method.MethodHandle);
                prepared++;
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

    private void Discover()
    {
        // One candidate assembly per discovery interval; no file scans and no
        // triggering serializer creation or SpaceCore registration.
        var assembly = AppDomain.CurrentDomain.GetAssemblies().FirstOrDefault(a =>
        {
            string name = a.GetName().Name ?? "";
            return !seen.Contains(a) && !a.IsCollectible &&
                (name == "Microsoft.GeneratedCode" || name.EndsWith(".XmlSerializers", StringComparison.Ordinal));
        });
        if (assembly == null) return;
        seen.Add(assembly);
        try
        {
            foreach (var type in assembly.GetTypes().Where(t =>
                typeof(XmlSerializationReader).IsAssignableFrom(t) && !t.IsAbstract && !t.ContainsGenericParameters &&
                t.Namespace == "Microsoft.Xml.Serialization.GeneratedAssembly"))
            {
                foreach (var method in type.GetMethods(BindingFlags.Instance | BindingFlags.Public |
                    BindingFlags.NonPublic | BindingFlags.DeclaredOnly)
                    .Where(m => m.Name.StartsWith("Read", StringComparison.Ordinal) && !m.IsAbstract &&
                        !m.ContainsGenericParameters && m.GetMethodBody() != null)
                    .OrderByDescending(m => m.Name.Contains("SaveGame", StringComparison.Ordinal)))
                {
                    if (admitted.Count >= Limit) return;
                    if (!admitted.Add(method.MethodHandle)) continue;
                    pending.Enqueue(method); discovered++;
                }
            }
        }
        catch { failures++; }
    }

    internal object Report() => new { discovered, prepared, pending = pending.Count, failures,
        totalMs = elapsedTicks * 1000d / Stopwatch.Frequency, maxMethodMs = maxTicks * 1000d / Stopwatch.Frequency };
    internal void Stop() => helper.Events.GameLoop.UpdateTicked -= Tick;
}

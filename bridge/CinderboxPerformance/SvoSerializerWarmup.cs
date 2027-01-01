using System.Collections.Concurrent;
using System.Diagnostics;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Xml.Serialization;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// Alpha.18: one cancellable metadata/JIT-only worker. The game update callback
// is only a title/load gate, never a serializer discovery or preparation lane.
internal sealed class SvoSerializerWarmup
{
    private const int Limit = 768, AssemblyLimit = 64, InspectionLimit = 256, PatchLimit = 64;
    private readonly IModHelper helper;
    private readonly Func<int> gameMode;
    private readonly int titleMode;
    private readonly SvoInteropRuntime? interop;
    private readonly SvoSerializerRegistration? registration;
    private readonly SvoXmlReaderRuntime? xml;
    private readonly SvoGeneratedReaderRuntime? generated = SvoGeneratedReaderRuntime.Create();
    private readonly SvoJitLedger localJit = new();
    private readonly SvoBackgroundLane lane = new();
    private readonly object inboxGate = new();
    private readonly Queue<Assembly> inbox = new();
    private readonly HashSet<Assembly> inInbox = [];
    // The following discovery collections belong exclusively to the worker.
    private readonly Dictionary<Assembly,int> seen = [];
    private readonly LinkedList<MethodInfo> pending = new();
    private readonly HashSet<RuntimeMethodHandle> queued = [], admitted = [];
    private Type[]? types;
    private int typeIndex;
    private bool initialScan = true;
    private readonly ConcurrentQueue<MethodInfo> patchCandidates = new();
    private int inspectionCount, candidateCount;
    private int workPending = 1, pendingCount, inboxCount, discovered, prepared, cached, busy, refused, failures;
    private long observedGeneration = -1, lateGenerations;
    private readonly SvoWarmupBudget budget = new();
    private int tickSubscribed, stopped, loadSuspended, patchCircuit;
    private readonly Phase tick = new(), discovery = new(), inspect = new(), jit = new(), names = new(), patch = new(), worker = new();

    private sealed class Phase
    {
        private long count, total, maximum;
        internal void Add(long start)
        {
            long value = Stopwatch.GetTimestamp()-start;
            Interlocked.Increment(ref count); Interlocked.Add(ref total,value);
            long old;
            while (value > (old = Interlocked.Read(ref maximum)) && Interlocked.CompareExchange(ref maximum,value,old) != old) { }
        }
        internal object Report() => new { count = Interlocked.Read(ref count), totalMs = Interlocked.Read(ref total)*1000d/Stopwatch.Frequency,
            maxMs = Interlocked.Read(ref maximum)*1000d/Stopwatch.Frequency };
    }

    private SvoSerializerWarmup(IModHelper helper, Func<int> mode, int titleMode, SvoInteropRuntime? interop, SvoSerializerRegistration? registration, SvoXmlReaderRuntime? xml)
    { this.helper = helper; gameMode = mode; this.titleMode = titleMode; this.interop = interop; this.registration = registration; this.xml = xml; }

    internal static SvoSerializerWarmup? Install(IModHelper helper, Assembly pbs, SvoInteropRuntime? interop, SvoSerializerRegistration? registration, SvoXmlReaderRuntime? xml)
    {
        if (pbs.ManifestModule.ModuleVersionId != SvoRuntime.PbsMvid || !RuntimeFeature.IsDynamicCodeCompiled) return null;
        SvoSerializerWarmup? r = null;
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
            if (getter?.IsStatic == true && getter.ReturnType == typeof(int)) mode = getter.CreateDelegate<Func<int>>();
            else if (getter?.IsStatic == true && getter.ReturnType == typeof(byte))
            {
                var read = getter.CreateDelegate<Func<byte>>(); mode = () => read();
            }
            else if (field?.IsStatic == true && (field.FieldType == typeof(int) || field.FieldType == typeof(byte)))
                mode = () => Convert.ToInt32(field.GetValue(null));
            if (mode == null) return null;
            r = new(helper, mode, Convert.ToInt32(title.GetRawConstantValue()), interop, registration, xml);
            // Subscribe before the initial worker snapshot to avoid missed loads.
            AppDomain.CurrentDomain.AssemblyLoad += r.AssemblyLoaded;
            helper.Events.GameLoop.OneSecondUpdateTicked += r.OnSecond;
            helper.Events.GameLoop.ReturnedToTitle += r.OnTitle;
            return r;
        }
        catch { r?.Stop(); return null; }
    }

    private bool AtTitle() => Context.ScreenId == 0 && !Context.IsWorldReady && gameMode() == titleMode && Volatile.Read(ref loadSuspended) == 0;
    private void OnTitle(object? sender, ReturnedToTitleEventArgs e)
    {
        Volatile.Write(ref loadSuspended,0);
        Volatile.Write(ref workPending,1);
    }

    internal void SuspendForLoad()
    {
        Volatile.Write(ref loadSuspended,1);
        lane.Cancel();
    }

    private void Tick(object? sender, UpdateTickingEventArgs e)
    {
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (Context.ScreenId != 0) return;
            if (!AtTitle()) lane.Cancel();
            if (!lane.Busy) UnsubscribeTick();
        }
        catch { lane.Cancel(); UnsubscribeTick(); Interlocked.Increment(ref failures); }
        finally { tick.Add(start); }
    }

    private void UnsubscribeTick()
    {
        if (Interlocked.Exchange(ref tickSubscribed,0) != 0) helper.Events.GameLoop.UpdateTicking -= Tick;
    }

    private void OnSecond(object? sender, OneSecondUpdateTickedEventArgs e)
    {
        if (Context.ScreenId != 0 || Volatile.Read(ref stopped) != 0) return;
        try
        {
            if (!AtTitle()) { lane.Cancel(); return; }
            if (lane.Busy) return;
            UnsubscribeTick();
            // Harmony is never touched by the background worker. At most one
            // prescreened patch in this dedicated title-only publication phase.
            if (Volatile.Read(ref patchCircuit) == 0 && patchCandidates.TryDequeue(out var candidate))
            {
                long start = Stopwatch.GetTimestamp();
                try { generated?.InstallCandidate(candidate); }
                catch { Interlocked.Increment(ref failures); }
                finally
                {
                    patch.Add(start);
                    if (Stopwatch.GetElapsedTime(start).TotalMilliseconds > 16)
                        Volatile.Write(ref patchCircuit,1); // no recurring patch stalls
                }
                return; // don't compete with metadata/JIT during Harmony publication
            }
            if (!budget.CanStart(Environment.TickCount64)) return;
            long generation = registration?.Generation ?? 0;
            if (Volatile.Read(ref workPending) == 0 && Volatile.Read(ref inboxCount) == 0 &&
                generation == Interlocked.Read(ref observedGeneration) && registration?.HasPending != true &&
                xml?.NeedsBuild != true) return;
            if (Interlocked.Exchange(ref tickSubscribed,1) == 0) helper.Events.GameLoop.UpdateTicking += Tick;
            if (!lane.TryStart(Work)) UnsubscribeTick();
        }
        catch { lane.Cancel(); UnsubscribeTick(); Interlocked.Increment(ref failures); budget.Trip(); }
    }

    private static bool SerializerAssembly(Assembly assembly)
    {
        try { string name = assembly.GetName().Name ?? ""; return !assembly.IsCollectible &&
            (name == "Microsoft.GeneratedCode" || name.EndsWith(".XmlSerializers",StringComparison.Ordinal)); }
        catch { return false; }
    }
    private void AssemblyLoaded(object? sender, AssemblyLoadEventArgs e) => Enqueue(e.LoadedAssembly);
    private void Enqueue(Assembly assembly)
    {
        if (Volatile.Read(ref stopped) != 0 || !SerializerAssembly(assembly)) return;
        lock (inboxGate)
        {
            if (inbox.Count >= AssemblyLimit || !inInbox.Add(assembly)) return;
            inbox.Enqueue(assembly); Volatile.Write(ref inboxCount,inbox.Count);
        }
    }
    private Assembly? TakeAssembly()
    {
        // Already-created registered serializer assemblies take priority over
        // early AssemblyLoad notifications (dynamic types may not yet exist).
        if (registration?.TryTakeAssembly(out var registered) == true) return registered;
        lock (inboxGate)
        {
            if (!inbox.TryDequeue(out var assembly)) return null;
            inInbox.Remove(assembly); Volatile.Write(ref inboxCount,inbox.Count); return assembly;
        }
    }

    private bool DiscoverStep(CancellationToken token)
    {
        if (token.IsCancellationRequested || admitted.Count >= 4096) return false;
        if (initialScan)
        {
            initialScan = false;
            foreach (var a in AppDomain.CurrentDomain.GetAssemblies()) Enqueue(a);
        }
        if (types == null || typeIndex >= types.Length)
        {
            types = null; typeIndex = 0;
            var assembly = TakeAssembly();
            if (assembly == null) return false;
            if (assembly.IsCollectible || (seen.Count >= AssemblyLimit && !seen.ContainsKey(assembly))) return true;
            seen.TryGetValue(assembly, out int attempts);
            if (attempts >= 3) return true;
            seen[assembly] = attempts+1;
            try { types = assembly.GetTypes(); }
            catch (ReflectionTypeLoadException ex) { types = ex.Types.OfType<Type>().ToArray(); }
            return true;
        }
        var type = types[typeIndex++];
        if (!typeof(XmlSerializationReader).IsAssignableFrom(type) || type.IsAbstract || type.ContainsGenericParameters ||
            type.Namespace != "Microsoft.Xml.Serialization.GeneratedAssembly") return true;
        xml?.Observe(type);
        var additions = type.GetMethods(BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly)
            .Where(m => m.Name.StartsWith("Read",StringComparison.Ordinal) && !m.IsAbstract && !m.ContainsGenericParameters)
            .OrderByDescending(m => m.Name.Contains("SaveGame",StringComparison.Ordinal)).Take(Limit);
        foreach (var method in additions.Reverse())
        {
            if (token.IsCancellationRequested) break;
            if (admitted.Contains(method.MethodHandle) || !queued.Add(method.MethodHandle)) continue;
            pending.AddFirst(method); Interlocked.Increment(ref discovered);
        }
        while (pending.Count > Limit) { queued.Remove(pending.Last!.Value.MethodHandle); pending.RemoveLast(); }
        return true;
    }

    private void Work(CancellationToken token)
    {
        long start = Stopwatch.GetTimestamp();
        try
        {
            long generation = registration?.Generation ?? 0;
            long old = Interlocked.Exchange(ref observedGeneration,generation);
            if (old >= 0 && generation > old) Interlocked.Add(ref lateGenerations,generation-old);
            // Max four discovery steps, one XML chunk and four JIT attempts;
            // a single native operation can exceed this soft elapsed budget.
            for (int i=0; i<4 && !token.IsCancellationRequested && Stopwatch.GetElapsedTime(start).TotalMilliseconds < 20; i++)
            {
                long t = Stopwatch.GetTimestamp();
                bool more;
                try { more = DiscoverStep(token); }
                finally { discovery.Add(t); }
                if (budget.Observe(Stopwatch.GetElapsedTime(t).TotalMilliseconds,false,Environment.TickCount64)) return;
                if (!more) break;
            }
            if (!token.IsCancellationRequested && !budget.IsOpen && xml?.NeedsBuild == true)
            {
                long t = Stopwatch.GetTimestamp(); try { xml.BuildWorker(token); } finally { names.Add(t); }
                if (budget.Observe(Stopwatch.GetElapsedTime(t).TotalMilliseconds,false,Environment.TickCount64)) return;
            }
            for (int i=0; i<4 && !token.IsCancellationRequested && !budget.IsOpen &&
                Stopwatch.GetElapsedTime(start).TotalMilliseconds < 25 && pending.First is { } next; i++)
            {
                var method = next.Value; pending.RemoveFirst(); queued.Remove(method.MethodHandle);
                if (admitted.Count >= 4096) { pending.Clear(); queued.Clear(); break; }
                if (method.GetMethodBody() == null) continue;
                if (generated != null && inspectionCount < InspectionLimit && candidateCount < PatchLimit && Volatile.Read(ref patchCircuit) == 0)
                {
                    inspectionCount++;
                    long t = Stopwatch.GetTimestamp();
                    bool candidate;
                    try { candidate = generated.Candidate(method); } finally { inspect.Add(t); }
                    if (budget.Observe(Stopwatch.GetElapsedTime(t).TotalMilliseconds,false,Environment.TickCount64))
                    { pending.AddFirst(method); queued.Add(method.MethodHandle); return; }
                    if (candidate && !token.IsCancellationRequested)
                    {
                        candidateCount++; patchCandidates.Enqueue(method); admitted.Add(method.MethodHandle);
                        continue; // Harmony will compile the replacement; don't pre-JIT the original.
                    }
                }
                if (token.IsCancellationRequested) { pending.AddFirst(method); queued.Add(method.MethodHandle); break; }
                long jitStart = Stopwatch.GetTimestamp();
                try
                {
                    var result = interop != null ? interop.PrepareSpeculative(method,token) : localJit.PrepareSpeculative(method,token);
                    switch (result)
                    {
                        case SvoJitLedger.Result.Prepared: Interlocked.Increment(ref prepared); break;
                        case SvoJitLedger.Result.Cached: Interlocked.Increment(ref cached); break;
                        case SvoJitLedger.Result.Busy: Interlocked.Increment(ref busy); break;
                        default: Interlocked.Increment(ref refused); break;
                    }
                    if (token.IsCancellationRequested && result == SvoJitLedger.Result.Refused)
                    { pending.AddFirst(method); queued.Add(method.MethodHandle); break; }
                    admitted.Add(method.MethodHandle);
                }
                catch { Interlocked.Increment(ref failures); admitted.Add(method.MethodHandle); }
                finally { jit.Add(jitStart); }
                double duration = Stopwatch.GetElapsedTime(jitStart).TotalMilliseconds;
                if (budget.Observe(duration,true,Environment.TickCount64)) break;
            }
        }
        catch { Interlocked.Increment(ref failures); budget.Trip(); }
        finally
        {
            Volatile.Write(ref pendingCount,pending.Count);
            Volatile.Write(ref workPending, initialScan || pending.Count != 0 || (types != null && typeIndex < types.Length)
                || Volatile.Read(ref inboxCount) != 0 ? 1 : 0);
            worker.Add(start);
        }
    }

    internal object Report() => new { discovered, prepared, cached, busy, refused, failures, pending = Volatile.Read(ref pendingCount),
        observedGeneration = Interlocked.Read(ref observedGeneration), lateGenerations = Interlocked.Read(ref lateGenerations),
        outstandingGenerations = Math.Max(0,(registration?.Generation ?? 0)-Interlocked.Read(ref observedGeneration)),
        discoveryPending = Volatile.Read(ref workPending) != 0, inbox = Volatile.Read(ref inboxCount), patchCandidates = patchCandidates.Count,
        active = lane.Busy, ordinaryTickSubscribed = Volatile.Read(ref tickSubscribed) != 0,
        circuitOpen = budget.IsOpen, patchCircuitOpen = Volatile.Read(ref patchCircuit) != 0,
        scheduling = budget.Report(),
        phases = new { titleGate = tick.Report(), discovery = discovery.Report(), readerInspection = inspect.Report(),
            jit = jit.Report(), xmlNames = names.Report(), harmonyPublication = patch.Report(), worker = worker.Report() },
        generated = generated?.Report(), registration = registration?.Report(), xml = xml?.Report(), localJit = localJit.Report() };

    internal void Stop()
    {
        if (Interlocked.Exchange(ref stopped,1) != 0) return;
        AppDomain.CurrentDomain.AssemblyLoad -= AssemblyLoaded;
        helper.Events.GameLoop.OneSecondUpdateTicked -= OnSecond;
        helper.Events.GameLoop.ReturnedToTitle -= OnTitle;
        UnsubscribeTick(); lane.Dispose();
        generated?.Stop();
    }
}
